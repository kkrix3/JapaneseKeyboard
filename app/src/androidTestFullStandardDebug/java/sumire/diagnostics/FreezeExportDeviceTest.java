package sumire.diagnostics;

import static org.junit.Assert.*;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.database.Cursor;
import androidx.core.content.FileProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

@RunWith(AndroidJUnit4.class)
public class FreezeExportDeviceTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test public void launcherTargetsSeparateProcessAndProvider() throws Exception {
        String pkg = context.getPackageName();
        ComponentName target = new ComponentName(pkg, FreezeExportActivity.class.getName());
        ShortcutInfo shortcut = context.getSystemService(ShortcutManager.class).getManifestShortcuts().stream()
            .filter(s -> "freeze_log_export".equals(s.getId())).findFirst().get();
        assertEquals(target, shortcut.getIntent().getComponent());
        assertEquals("com.kazumaproject.markdownhelperkeyboard.setting_activity.LaunchableMainActivity",
            shortcut.getActivity().getClassName());
        PackageManager pm = context.getPackageManager();
        assertEquals(pkg + ":freeze_export", pm.getActivityInfo(target, 0).processName);
        var provider = pm.resolveContentProvider(pkg + ".freeze-export", 0);
        assertEquals(pkg + ":freeze_export", provider.processName);
        assertFalse(provider.exported);
        assertTrue(provider.grantUriPermissions);
    }

    @Test public void copiesUseRecordTimeAndStayReadableAfterJournalRotation() throws Exception {
        File root = new File(context.getCacheDir(), "fixture-" + UUID.randomUUID());
        assertTrue(root.mkdir());
        File session = FreezeLogExport.createSession(context.getCacheDir());
        File latest = new File(root, "sumire-freeze.txt");
        File prior = new File(root, "sumire-freeze-previous.txt");
        final String record = "event=ime_waiting tMs=37 pending=7\n";
        try {
            assertArrayEquals(new File[]{null, null}, FreezeLogExport.capture(root, session));
            write(latest, record + "synthetic-unrelated-line\nevent=ime_waiting unknown=7\nevent=ime_waiting pending=8");
            write(prior, "event=main_pulse tMs=3\n");
            long date = 1700000000000L;
            assertTrue(latest.setLastModified(date));
            File[] copies = FreezeLogExport.capture(root, session);
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date(date));
            assertEquals("sumire-freeze-" + stamp + "-current.txt", copies[0].getName());
            assertTrue(copies[1].getName().endsWith("-previous.txt"));
            assertNull(FreezeLogExport.savedCopy(session, "../sumire-freeze.txt"));
            assertTrue(latest.renameTo(prior));
            write(latest, "event=main_pulse tMs=9\n");
            Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".freeze-export", copies[0]);
            try (Cursor c = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                assertTrue(c.moveToFirst());
                assertEquals(copies[0].getName(), c.getString(0));
            }
            try (InputStream in = context.getContentResolver().openInputStream(uri);
                 java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] data = new byte[512];
                int n;
                while ((n = in.read(data)) != -1) out.write(data, 0, n);
                assertEquals(record, out.toString("US-ASCII"));
            }
        } finally {
            for (File dir : new File[]{root, session}) {
                File[] files = dir.listFiles();
                if (files != null) for (File file : files) file.delete();
                dir.delete();
            }
        }
    }

    private static void write(File file, String text) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.US_ASCII));
        }
    }
}
