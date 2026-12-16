package app.pinshuffle.extension;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Map;
import java.util.WeakHashMap;

/** Shows a floating Shuffle button while a board is on screen. */
final class ShuffleButton implements Application.ActivityLifecycleCallbacks {
    /** Board screens are built from views in this package, whose names Pinterest keeps. */
    private static final String BOARD_VIEWS = "com.pinterest.feature.board.detail.";

    private final Map<Activity, Watcher> watchers = new WeakHashMap<>();

    @Override
    public void onActivityResumed(Activity activity) {
        Watcher watcher = watchers.get(activity);
        if (watcher == null) {
            watcher = new Watcher(activity);
            watchers.put(activity, watcher);
        }
        watcher.start();
    }

    @Override
    public void onActivityPaused(Activity activity) {
        Watcher watcher = watchers.get(activity);
        if (watcher != null) watcher.stop();
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
        watchers.remove(activity);
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle state) {}

    @Override
    public void onActivityStarted(Activity activity) {}

    @Override
    public void onActivityStopped(Activity activity) {}

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle state) {}

    private static final class Watcher implements ViewTreeObserver.OnGlobalLayoutListener, Runnable {
        private final Activity activity;
        private TextView button;
        private TextView loadButton;
        private TextView reportButton;
        private TextView topButton;
        private BoardLoader loader;
        private boolean queued;
        private int ticks;

        /** Updates the pin count on the button while a board is loading. */
        private final Runnable counter = new Runnable() {
            @Override
            public void run() {
                if (loader == null) return;
                if (++ticks % 3 == 0) Board.count(activity);
                loadButton.setText("Stop (" + Shuffle.LOADED.size() + " pins)");
                loadButton.postDelayed(this, 1000);
            }
        };

        Watcher(Activity activity) {
            this.activity = activity;
        }

        void start() {
            View root = activity.getWindow().getDecorView();
            root.getViewTreeObserver().removeOnGlobalLayoutListener(this);
            root.getViewTreeObserver().addOnGlobalLayoutListener(this);
            onGlobalLayout();
        }

        void stop() {
            View root = activity.getWindow().getDecorView();
            root.getViewTreeObserver().removeOnGlobalLayoutListener(this);
            if (loader != null) loader.cancel();
        }

        /** Layouts happen constantly while scrolling, so the screen is checked a few times a second at most. */
        @Override
        public void onGlobalLayout() {
            if (queued) return;
            queued = true;
            activity.getWindow().getDecorView().postDelayed(this, 200);
        }

        @Override
        public void run() {
            queued = false;
            boolean board = hasBoardView(activity.getWindow().getDecorView());
            Shuffle.onBoard = board;
            if (board && button == null) addButtons();
            if (!board && loader != null) loader.cancel();
            if (button != null) {
                int wanted = board ? View.VISIBLE : View.GONE;
                if (button.getVisibility() != wanted) button.setVisibility(wanted);
                if (loadButton.getVisibility() != wanted) loadButton.setVisibility(wanted);
                if (reportButton.getVisibility() != wanted) reportButton.setVisibility(wanted);
                if (topButton.getVisibility() != wanted) topButton.setVisibility(wanted);
            }
        }

        private static boolean hasBoardView(View view) {
            if (view.getVisibility() != View.VISIBLE) return false;
            if (view.getClass().getName().startsWith(BOARD_VIEWS)) return true;
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    if (hasBoardView(group.getChildAt(i))) return true;
                }
            }
            return false;
        }

        private void addButtons() {
            button = makeButton("Shuffle", 144);
            button.setOnClickListener(view -> {
                Shuffle.newOrder();
                apply("Shuffled");
            });
            button.setOnLongClickListener(view -> {
                Shuffle.normalOrder();
                apply("Back to normal order:");
                return true;
            });

            topButton = makeButton("Top", 256);
            topButton.setOnClickListener(view -> {
                if (loader != null) loader.cancel();
                toTop(() -> {});
            });

            reportButton = makeButton("Report", 312);
            reportButton.setOnClickListener(view -> {
                Report.copy(activity);
                toast("Report copied. Paste it in your chat with Claude.");
            });

            loadButton = makeButton("Load all", 200);
            loadButton.setOnClickListener(view -> {
                if (loader != null) {
                    loader.cancel();
                    return;
                }
                loader = BoardLoader.start(activity.getWindow().getDecorView(), message -> {
                    loader = null;
                    loadButton.setText("Load all");
                    loadButton.setKeepScreenOn(false);
                    loadButton.removeCallbacks(counter);
                    Board.count(activity);
                    int total = Shuffle.LOADED.size();
                    // Now that everything is loaded, mix it all together rather than page by page.
                    toast(message + " " + total + " pins.");
                    if (Shuffle.shuffled()) apply("Shuffled");
                });
                if (loader == null) {
                    toast("Nothing to scroll here.");
                } else {
                    Shuffle.LOADED.clear();
                    Board.count(activity);
                    ticks = 0;
                    loadButton.setKeepScreenOn(true);
                    counter.run();
                }
            });
        }

        private TextView makeButton(String label, int bottomDp) {
            float dp = activity.getResources().getDisplayMetrics().density;
            GradientDrawable background = new GradientDrawable();
            background.setColor(Color.rgb(230, 0, 35));
            background.setCornerRadius(24 * dp);

            TextView view = new TextView(activity);
            view.setText(label);
            view.setTextColor(Color.WHITE);
            view.setTextSize(15);
            view.setPadding((int) (20 * dp), (int) (12 * dp), (int) (20 * dp), (int) (12 * dp));
            view.setBackground(background);
            view.setElevation(8 * dp);

            FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END);
            place.setMargins(0, 0, (int) (16 * dp), (int) (bottomDp * dp));
            activity.addContentView(view, place);
            return view;
        }

        private void apply(String done) {
            int pins = Board.reorder(activity);
            if (pins == 0) {
                toast("Couldn't find the pins. Please tap Report and send it to Claude.");
                return;
            }
            toTop(() -> {
                View root = activity.getWindow().getDecorView();
                View list = BoardLoader.list(root);
                Runnable finish = () -> {
                    Board.checkKept();
                    toast(done + " " + pins + " pins");
                };
                if (list != null && Board.reset(list) > 0) {
                    list.postDelayed(finish, 500);
                } else {
                    BoardLoader.sweep(root, finish);
                }
            });
        }

        /** Scrolls up without touching what is loaded. */
        private void toTop(Runnable then) {
            BoardLoader.toTop(activity.getWindow().getDecorView(), then);
        }

        private void toast(String text) {
            Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
        }
    }
}
