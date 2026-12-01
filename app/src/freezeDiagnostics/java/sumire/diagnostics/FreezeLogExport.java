package sumire.diagnostics;

import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Reads only the two probe journals. All methods touching disk run off the UI thread. */
final class FreezeLogExport {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final String NUMBER = "(?:tMs|entry|watch|state|registered|configRegistered|pending|nonemptyMs|oldestPendingMs|loadMs|metadataMs|batchOldestMs|candidate|reading|label|zeroQuery|otherFilter|watcher|keyPopup|batch|batchNonemptyMs|detachMs|dispatchEndMs|mainPosted|postRejected|mainCallbackStarts|pulseLateMs)=-?[0-9]+";
    private static final Pattern RECORD = Pattern.compile("event=(?:first_ime_shown|ime_waiting|ime_settings_request|first_settings_create|settings_create|settings_new_intent|main_pulse|settings_sample|metadata_success|metadata_failed|dispatch_begin|dispatch_end)(?: " + NUMBER + "){1,40}");
    private static final Pattern EXPORT_NAME = Pattern.compile("sumire-freeze-[0-9]{8}-[0-9]{6}-(current|previous)\\.txt");

    static File createSession(File cache) throws IOException {
        File root = new File(cache, "freeze-export");
        File session = new File(root, UUID.randomUUID().toString());
        if (!session.mkdirs()) throw new IOException();
        Calendar cutoff = Calendar.getInstance();
        cutoff.add(Calendar.DAY_OF_YEAR, -2);
        File[] old = root.listFiles();
        if (old != null) for (File dir : old) {
            if (dir.lastModified() >= cutoff.getTimeInMillis()) continue;
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) file.delete();
            dir.delete();
        }
        return session;
    }

    static File savedCopy(File session, String name) {
        if (session == null || name == null || !EXPORT_NAME.matcher(name).matches()) return null;
        File file = new File(session, name);
        return file.isFile() ? file : null;
    }

    static File[] capture(File root, File session) throws IOException {
        if (root == null) throw new IOException();
        // A rename between the two opens can make the two paths point to the same
        // journal. Pin both descriptors and retry that rotation, before making copies.
        for (int attempt = 0; attempt < 3; attempt++) {
            try (FileInputStream current = open(new File(root, "sumire-freeze.txt"));
                 FileInputStream previous = open(new File(root, "sumire-freeze-previous.txt"))) {
                StructStat a = current == null ? null : Os.fstat(current.getFD());
                StructStat b = previous == null ? null : Os.fstat(previous.getFD());
                if (a != null && b != null && a.st_ino == b.st_ino && a.st_dev == b.st_dev) continue;
                return new File[]{copy(current, a, session, "current"), copy(previous, b, session, "previous")};
            } catch (ErrnoException e) {
                throw new IOException(e);
            }
        }
        throw new IOException();
    }

    private static FileInputStream open(File source) throws IOException {
        try {
            return new FileInputStream(source);
        } catch (FileNotFoundException e) {
            if (source.exists()) throw e;
            return null;
        }
    }

    private static File copy(FileInputStream source, StructStat info, File session, String slot) throws IOException {
        if (source == null || info.st_size == 0) return null;
        if (info.st_size > MAX_BYTES) throw new IOException();
        // Only export bytes present at fstat. A writer may append or rotate after this.
        byte[] bytes = new byte[(int) info.st_size];
        int count = 0;
        while (count < bytes.length) {
            int read = source.read(bytes, count, bytes.length - count);
            if (read < 0) break;
            count += read;
        }
        String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date(info.st_mtime * 1000));
        File target = new File(session, "sumire-freeze-" + timestamp + "-" + slot + ".txt");
        try (FileOutputStream out = new FileOutputStream(target)) {
            int start = 0;
            for (int i = 0; i < count; i++) if (bytes[i] == '\n') {
                int length = i - start;
                if (length <= 2048 && RECORD.matcher(new String(bytes, start, length, StandardCharsets.US_ASCII)).matches()) {
                    out.write(bytes, start, length + 1);
                }
                start = i + 1;
            }
        }
        if (target.length() > 0) return target;
        target.delete();
        return null;
    }

    private FreezeLogExport() {}
}
