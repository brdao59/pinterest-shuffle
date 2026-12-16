package app.pinshuffle.extension;

import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;

/**
 * Loads a whole board by scrolling it, the same way a finger would, then goes back to the top.
 * It only uses the standard scrolling methods, so it doesn't depend on Pinterest's renamed classes.
 */
final class BoardLoader implements Runnable {
    interface Done {
        void finished(String message);
    }

    private static final long STEP = 250;
    /** How long the list has to stay at the bottom before it counts as the end. */
    private static final long WAIT_AT_END = 8000;
    /** Some feeds never end, so loading gives up after this long. */
    private static final long LIMIT = 5 * 60 * 1000;

    private final View list;
    private final Done done;
    private final long started = SystemClock.uptimeMillis();
    private long lastMoved = started;
    private boolean returning;
    private String result;

    private BoardLoader(View list, Done done) {
        this.list = list;
        this.done = done;
    }

    static BoardLoader start(View root, Done done) {
        View list = largestScrollable(root, null);
        if (list == null) return null;
        BoardLoader loader = new BoardLoader(list, done);
        list.post(loader);
        return loader;
    }

    /** Stops where the board currently is. */
    void cancel() {
        list.removeCallbacks(this);
        done.finished("Stopped loading.");
    }

    @Override
    public void run() {
        if (!list.isAttachedToWindow()) {
            done.finished("Stopped loading.");
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (returning) {
            if (list.canScrollVertically(-1) && now - lastMoved < LIMIT) {
                list.scrollBy(0, -list.getHeight());
                list.postDelayed(this, 16);
            } else {
                done.finished(result);
            }
            return;
        }
        if (list.canScrollVertically(1)) {
            list.scrollBy(0, list.getHeight() * 3 / 4);
            lastMoved = now;
        }
        boolean atEnd = now - lastMoved >= WAIT_AT_END;
        if (atEnd || now - started >= LIMIT) {
            result = atEnd ? "Whole board loaded." : "Stopped after 5 minutes.";
            returning = true;
            lastMoved = now;
        }
        list.postDelayed(this, STEP);
    }

    private static View largestScrollable(View view, View best) {
        if (view.getVisibility() != View.VISIBLE) return best;
        if ((view.canScrollVertically(1) || view.canScrollVertically(-1))
                && (best == null || area(view) >= area(best))) {
            best = view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                best = largestScrollable(group.getChildAt(i), best);
            }
        }
        return best;
    }

    private static long area(View view) {
        return (long) view.getWidth() * view.getHeight();
    }
}
