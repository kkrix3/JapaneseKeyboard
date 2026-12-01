package sumire.diagnostics;

import androidx.core.content.FileProvider;
import com.kazumaproject.markdownhelperkeyboard.setting_activity.Application;

/** Serves only the immutable export copies, in the same separate process as the picker. */
public final class FreezeExportProvider extends FileProvider {
    @Override public boolean onCreate() {
        Application app = (Application) getContext().getApplicationContext();
        app.setDiagnosticExportProcess(true);
        return super.onCreate();
    }
}
