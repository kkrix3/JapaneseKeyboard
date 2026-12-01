package sumire.diagnostics;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;
import com.kazumaproject.markdownhelperkeyboard.R;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class FreezeExportActivity extends Activity {
    private static final int SAVE_DOCUMENT = 1;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private File session;
    private File[] copies = new File[2];
    private int selected;
    private String awaitingSave;
    private TextView status;
    private RadioGroup choices;
    private Button save, share;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        setContentView(scroll);
        choices = new RadioGroup(this);
        layout.addView(choices);
        save = new Button(this);
        save.setText(R.string.freeze_save);
        save.setOnClickListener(v -> save());
        layout.addView(save);
        share = new Button(this);
        share.setText(R.string.freeze_share);
        share.setOnClickListener(v -> share());
        layout.addView(share);
        status = new TextView(this);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        layout.addView(status);
        enableActions(false);

        if (state != null) {
            selected = state.getInt("selected");
            String directory = state.getString("session");
            if (directory != null) {
                session = new File(new File(getCacheDir(), "freeze-export"), directory);
                awaitingSave = state.getString("awaitingSave");
                File[] restored = new File[2];
                for (int i = 0; i < restored.length; i++) {
                    restored[i] = FreezeLogExport.savedCopy(session, state.getString("copy" + i));
                }
                show(restored);
                return;
            }
        }
        io.execute(() -> {
            try {
                File directory = FreezeLogExport.createSession(getCacheDir());
                File[] files = FreezeLogExport.capture(getExternalFilesDir(null), directory);
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    session = directory;
                    show(files);
                });
            } catch (IOException | SecurityException e) {
                runOnUiThread(() -> status.setText(R.string.freeze_error));
            }
        });
    }

    private void show(File[] files) {
        copies = files;
        for (int i = 0; i < files.length; i++) {
            if (files[i] == null) continue;
            RadioButton option = new RadioButton(this);
            option.setId(View.generateViewId());
            int slot = i;
            option.setText(getString(i == 0 ? R.string.freeze_latest : R.string.freeze_previous) + "\n" + files[i].getName());
            option.setOnCheckedChangeListener((v, checked) -> { if (checked) selected = slot; });
            choices.addView(option);
            if (i == selected || files[selected] == null) option.setChecked(true);
        }
        if (files[selected] == null) status.setText(R.string.freeze_empty);
        enableActions(files[selected] != null);
    }

    private void enableActions(boolean enabled) {
        save.setEnabled(enabled);
        share.setEnabled(enabled);
    }

    private void save() {
        awaitingSave = copies[selected].getName();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/plain").putExtra(Intent.EXTRA_TITLE, awaitingSave);
        try {
            startActivityForResult(intent, SAVE_DOCUMENT);
        } catch (ActivityNotFoundException e) {
            awaitingSave = null;
            status.setText(R.string.freeze_error);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SAVE_DOCUMENT) return;
        String name = awaitingSave;
        awaitingSave = null;
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri destination = data.getData();
        File copy = FreezeLogExport.savedCopy(session, name);
        if (copy == null || !"content".equals(destination.getScheme())) {
            status.setText(R.string.freeze_error);
            return;
        }
        enableActions(false);
        io.execute(() -> {
            int message = R.string.freeze_saved;
            try (FileInputStream in = new FileInputStream(copy);
                 OutputStream out = getContentResolver().openOutputStream(destination, "wt")) {
                if (out == null) throw new IOException();
                byte[] buffer = new byte[8192];
                int size;
                while ((size = in.read(buffer)) != -1) out.write(buffer, 0, size);
            } catch (IOException | RuntimeException e) {
                message = R.string.freeze_error;
            }
            int resultMessage = message;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                status.setText(resultMessage);
                enableActions(true);
            });
        });
    }

    private void share() {
        File file = copies[selected];
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".freeze-export", file);
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newRawUri(file.getName(), uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(send, getString(R.string.freeze_share)));
        } catch (ActivityNotFoundException e) {
            status.setText(R.string.freeze_error);
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (session != null) state.putString("session", session.getName());
        for (int i = 0; i < copies.length; i++) {
            if (copies[i] != null) state.putString("copy" + i, copies[i].getName());
        }
        state.putInt("selected", selected);
        state.putString("awaitingSave", awaitingSave);
    }

    @Override protected void onDestroy() {
        io.shutdown();
        super.onDestroy();
    }
}
