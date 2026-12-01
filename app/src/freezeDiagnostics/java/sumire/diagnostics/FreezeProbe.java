package sumire.diagnostics;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

import com.kazumaproject.markdownhelperkeyboard.R;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/** Called only from the diagnostic class transform. No callback, View or input is retained. */
public final class FreezeProbe {
    private static final String TAG = "SumireFreeze";
    private static final AtomicLong registered = new AtomicLong(), config = new AtomicLong();
    private static final AtomicLong posts = new AtomicLong(), rejected = new AtomicLong(), mainStarts = new AtomicLong();
    private static final AtomicLongArray sources = new AtomicLongArray(7);
    private static final AtomicBoolean firstIme = new AtomicBoolean();
    // Both lifecycle hooks run on the main looper.
    private static int requests;
    private static volatile int entries, watch;
    private static final ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "SumireFreezeWriter");
        t.setDaemon(true);
        return t;
    });

    private static volatile int loadState = -1, pending, batchSize;
    private static volatile long sinceNonempty = -1, batchNonemptyMs, detachedAt = -1, endAt = -1;
    private static volatile boolean oldestKnown;
    private static volatile long batchOldestMs = -1, loadAt = -1, metadataAt = -1;
    private static volatile long beatDue = -1;
    private static volatile boolean attached;
    // Accessed only on the writer thread.
    private static ScheduledFuture<?> preSettings; // Lifecycle (main) thread only.
    private static File journal;
    private static int nextThreshold = 1;

    private FreezeProbe() {}

    private static long time() { return SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime(); }
    public static void registered() { registered.incrementAndGet(); }
    public static void configRegistered() { config.incrementAndGet(); }
    public static void state(int value) {
        if (value == 0) loadAt = time(); // EmojiCompat.LOAD_STATE_LOADING
        loadState = value;
    }

    // AndroidX serializes mutations under its own lock, including unregister and batch clear.
    public static void pending(int size) {
        if (pending == 0 && size > 0) {
            sinceNonempty = time();
            oldestKnown = true;
        } else if (size < pending) {
            // No per-callback timestamps. A removal might have removed the oldest entry.
            oldestKnown = false;
        }
        if (size == 0) sinceNonempty = -1;
        pending = size;
    }

    public static void filterRegistration(View view) {
        int id = view.getId();
        int group = 4;
        if (id == R.id.suggestion_item_text_view) group = 0;
        else if (id == R.id.suggestion_item_yomi_text_view) group = 1;
        else if (id == R.id.suggestion_item_type_text_view) group = 2;
        else if (id == R.id.zero_query_item_text_view) group = 3;
        else if (id == com.kazumaproject.tenkey.R.id.popup_text ||
                 id == com.kazumaproject.tenkey.R.id.popup_text_active) group = 6;
        sources.incrementAndGet(group);
    }
    public static void watcherRegistration() { sources.incrementAndGet(5); }

    /** Same executor contract as handler::post. Keep the original runnable and async handler. */
    public static Executor mainExecutor(Handler handler) {
        return runnable -> {
            if (handler.post(runnable)) posts.incrementAndGet();
            else rejected.incrementAndGet();
        };
    }

    public static void deliveryStarted() {
        if (Looper.myLooper() == Looper.getMainLooper()) mainStarts.incrementAndGet();
    }

    public static void success() { metadata("metadata_success"); }
    public static void failed() { metadata("metadata_failed"); }
    private static void metadata(String result) {
        metadataAt = time();
        event(result);
    }

    public static void detach(int size) {
        long now = time();
        batchSize = size;
        batchNonemptyMs = sinceNonempty < 0 ? 0 : now - sinceNonempty;
        batchOldestMs = size > 0 && oldestKnown ? batchNonemptyMs : -1;
        detachedAt = now;
        endAt = -1;
    }

    public static void dispatchBegin() { event("dispatch_begin"); }
    public static void dispatchEnd() {
        endAt = time();
        event("dispatch_end");
    }

    public static void ime(Context context) {
        if (firstIme.compareAndSet(false, true)) {
            attach(context);
            event("first_ime_shown");
        }
    }

    public static void settingsRequest(Context context) {
        if (++requests > 3) return;
        attach(context);
        event("ime_settings_request");
        // A resumed task may receive no new onCreate.
        if (entries > 0) startPulse();
    }

    public static void settings(Context context) { activityEntry(context, false); }
    public static void settingsIntent(Context context) { activityEntry(context, true); }
    private static void activityEntry(Context context, boolean reused) {
        if (++entries > 3) return;
        attach(context);
        if (preSettings != null) preSettings.cancel(false);
        event(reused ? "settings_new_intent" : entries == 1 ? "first_settings_create" : "settings_create");
        startPulse();
    }

    // Lifecycle entry points run on the main thread. All disk access stays on the writer.
    private static void attach(Context context) {
        if (attached) return;
        Context app = context.getApplicationContext();
        writer.execute(() -> {
            File root = app.getExternalFilesDir(null);
            if (root == null) return;
            File file = new File(root, "sumire-freeze.txt");
            File previous = new File(root, "sumire-freeze-previous.txt");
            if (file.exists() && !file.renameTo(previous)) return;
            journal = file;
        });
        attached = true;
        if (entries > 0) return;
        preSettings = writer.scheduleWithFixedDelay(() -> {
            // At most one event per minute and only on exponential growth, before settings.
            int size = pending;
            if (entries == 0 && size >= nextThreshold) {
                event("ime_waiting");
                nextThreshold = size > Integer.MAX_VALUE / 2 ? Integer.MAX_VALUE : size * 2;
            }
        }, 1, 1, TimeUnit.MINUTES);
    }

    private static void startPulse() {
        int generation = ++watch;
        Handler main = new Handler(Looper.getMainLooper());
        long stop = SystemClock.uptimeMillis() + 120_000;
        Runnable pulse = new Runnable() {
            boolean first = true;
            @Override public void run() {
                if (watch != generation) return;
                long now = SystemClock.uptimeMillis();
                if (first || now - beatDue >= 250 || now >= stop) event("main_pulse");
                first = false;
                if (now < stop) {
                    beatDue = now + 500;
                    main.postAtTime(this, beatDue);
                } else beatDue = -1;
            }
        };
        beatDue = SystemClock.uptimeMillis();
        // Arm the independent observations first, even if the first main queue post blocks.
        for (int seconds : new int[]{1, 2, 5, 10, 20, 40, 80, 120}) {
            writer.schedule(() -> {
                if (watch == generation) event("settings_sample");
            }, seconds, TimeUnit.SECONDS);
        }
        main.post(pulse);
    }

    private static void event(String name) {
        if (!attached) return;
        String line = "event=" + name + " " + snapshot();
        Log.i(TAG, line);
        writer.execute(() -> {
            if (journal == null) return;
            try (FileOutputStream out = new FileOutputStream(journal, true)) {
                out.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
            } catch (IOException ignored) {
                // logcat remains available if external app storage becomes unavailable.
                journal = null;
            }
        });
    }

    static String snapshot() {
        long now = time(), due = beatDue, since = sinceNonempty;
        return "tMs=" + now + " entry=" + entries + " watch=" + watch + " state=" + loadState
            + " registered=" + registered.get() + " configRegistered=" + config.get()
            + " pending=" + pending + " nonemptyMs=" + (since < 0 ? 0 : Math.max(0, now - since))
            + " oldestPendingMs=" + (oldestKnown && since >= 0 ? Math.max(0, now - since) : -1)
            + " loadMs=" + loadAt + " metadataMs=" + metadataAt + " batchOldestMs=" + batchOldestMs
            + " candidate=" + sources.get(0) + " reading=" + sources.get(1) + " label=" + sources.get(2)
            + " zeroQuery=" + sources.get(3) + " otherFilter=" + sources.get(4) + " watcher=" + sources.get(5) + " keyPopup=" + sources.get(6)
            + " batch=" + batchSize + " batchNonemptyMs=" + batchNonemptyMs + " detachMs=" + detachedAt
            + " dispatchEndMs=" + endAt + " mainPosted=" + posts.get() + " postRejected=" + rejected.get()
            + " mainCallbackStarts=" + mainStarts.get()
            + " pulseLateMs=" + (due < 0 ? -1 : Math.max(0, SystemClock.uptimeMillis() - due));
    }
}
