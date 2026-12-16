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
        private boolean queued;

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
            if (board && button == null) addButton();
            if (button != null) {
                int wanted = board ? View.VISIBLE : View.GONE;
                if (button.getVisibility() != wanted) button.setVisibility(wanted);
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

        private void addButton() {
            float dp = activity.getResources().getDisplayMetrics().density;
            GradientDrawable background = new GradientDrawable();
            background.setColor(Color.rgb(230, 0, 35));
            background.setCornerRadius(24 * dp);

            button = new TextView(activity);
            button.setText("Shuffle");
            button.setTextColor(Color.WHITE);
            button.setTextSize(15);
            button.setPadding((int) (20 * dp), (int) (12 * dp), (int) (20 * dp), (int) (12 * dp));
            button.setBackground(background);
            button.setElevation(8 * dp);
            button.setOnClickListener(view -> {
                Shuffle.newOrder();
                toast("New order. Pull down to refresh the board.");
            });
            button.setOnLongClickListener(view -> {
                Shuffle.normalOrder();
                toast("Normal order. Pull down to refresh the board.");
                return true;
            });

            FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.END);
            place.setMargins(0, 0, (int) (16 * dp), (int) (144 * dp));
            activity.addContentView(button, place);
        }

        private void toast(String text) {
            Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
        }
    }
}
