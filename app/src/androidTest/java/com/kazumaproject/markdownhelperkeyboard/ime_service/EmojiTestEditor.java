package com.kazumaproject.markdownhelperkeyboard.ime_service;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.WindowInsets;
import android.widget.EditText;

/** Test-APK process. Its Activity resume cannot start the IME process's EmojiCompat loader. */
public final class EmojiTestEditor extends Activity {
    static final String STATE = "com.kazumaproject.markdownhelperkeyboard.test.EMOJI_EDITOR_STATE";
    private EditText editor;
    private String observer;
    private int edits;
    private boolean imeVisible;

    @Override public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        observer = getIntent().getStringExtra("observer");
        editor = new EditText(this);
        editor.setSingleLine();
        editor.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (s.length() > 0) {
                    edits++;
                    reportState();
                }
            }
        });
        setContentView(editor);
        editor.requestFocus();
        // Ancestor views can consume insets before they reach the editor. Read the window state.
        editor.getViewTreeObserver().addOnPreDrawListener(() -> {
            WindowInsets insets = editor.getRootWindowInsets();
            if (insets != null && imeVisible != insets.isVisible(WindowInsets.Type.ime())) {
                imeVisible = insets.isVisible(WindowInsets.Type.ime());
                reportState();
            }
            return true;
        });
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        editor.post(() -> {
            if (intent.getBooleanExtra("show", true)) {
                editor.getWindowInsetsController().show(WindowInsets.Type.ime());
            } else {
                editor.getWindowInsetsController().hide(WindowInsets.Type.ime());
            }
        });
    }

    private void reportState() {
        if (observer != null) {
            sendBroadcast(new Intent(STATE).setPackage(observer)
                    .putExtra("edits", edits).putExtra("visible", imeVisible));
        }
    }
}
