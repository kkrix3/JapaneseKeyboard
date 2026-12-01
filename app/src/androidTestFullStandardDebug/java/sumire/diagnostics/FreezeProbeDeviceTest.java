package sumire.diagnostics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.text.SpannedString;
import android.text.InputFilter;
import android.widget.TextView;
import androidx.emoji2.text.EmojiCompat;
import androidx.emoji2.viewsintegration.EmojiTextViewHelper;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.kazumaproject.markdownhelperkeyboard.R;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class FreezeProbeDeviceTest {
    private static Map<String, Long> counts() {
        Map<String, Long> result = new HashMap<>();
        for (String field : FreezeProbe.snapshot().split(" ")) {
            String[] parts = field.split("=");
            result.put(parts[0], Long.parseLong(parts[1]));
        }
        return result;
    }

    @Test public void repeatedRegistrationRemovalFanoutAndLateRegistration() {
        var device = InstrumentationRegistry.getInstrumentation();
        EmojiCompat original = EmojiCompat.isConfigured() ? EmojiCompat.get() : null;
        AtomicInteger failures = new AtomicInteger();
        EmojiCompat.InitCallback callback = new EmojiCompat.InitCallback() {
            @Override public void onFailed(Throwable ignored) { failures.incrementAndGet(); }
        };
        try {
            // Use the actual two AndroidX artifacts with deterministic failure and a synthetic view.
            device.runOnMainSync(() -> {
                EmojiCompat.Config config = new EmojiCompat.Config(
                    listener -> listener.onFailed(new IllegalStateException())) {};
                config.setMetadataLoadStrategy(EmojiCompat.LOAD_STRATEGY_MANUAL);
                EmojiCompat emoji = EmojiCompat.reset(config);
                var before = counts();
                emoji.registerInitCallback(callback);
                emoji.registerInitCallback(callback);
                assertEquals(2L, counts().get("pending").longValue());
                emoji.unregisterInitCallback(callback);
                assertEquals(0L, counts().get("pending").longValue());

                TextView view = new TextView(device.getTargetContext());
                view.setId(R.id.suggestion_item_text_view);
                InputFilter filter = new EmojiTextViewHelper(view).getFilters(new InputFilter[0])[0];
                filter.filter("a", 0, 1, new SpannedString(""), 0, 0);
                filter.filter("b", 0, 1, new SpannedString(""), 0, 0);
                assertEquals(2L, counts().get("candidate") - before.get("candidate"));
                emoji.registerInitCallback(callback);
                assertEquals(3L, counts().get("pending").longValue());
                emoji.load();
                var after = counts();
                assertEquals(3L, after.get("batch").longValue());
                assertEquals(0L, after.get("pending").longValue());
                assertEquals(EmojiCompat.LOAD_STATE_FAILED, after.get("state").intValue());
                assertEquals(3L, after.get("mainPosted") - before.get("mainPosted"));
                assertEquals(0L, after.get("mainCallbackStarts") - before.get("mainCallbackStarts"));
                assertTrue(after.get("dispatchEndMs") >= after.get("detachMs"));
                emoji.registerInitCallback(callback);
                assertEquals(6L, counts().get("registered") - before.get("registered"));
                assertEquals(0L, counts().get("pending").longValue());
            });
            device.waitForIdleSync();
            assertEquals(2, failures.get());
        } finally {
            EmojiCompat.reset(original);
        }
    }
}
