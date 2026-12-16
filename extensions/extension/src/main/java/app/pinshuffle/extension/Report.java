package app.pinshuffle.extension;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import java.util.ArrayDeque;
import java.util.List;

/**
 * A temporary testing aid. It notes how pins move through the app, as class names and counts only:
 * no pin, board or account details go into the report.
 */
final class Report {
    private Report() {}

    private static final int KEPT = 60;
    private static final ArrayDeque<String> LISTS = new ArrayDeque<>();

    /** Notes a list Pinterest just built. */
    static void saw(List<?> items) {
        try {
            if (items == null) return;
            int pins = 0;
            for (Object item : items) if (Shuffle.pinId(item) != null) pins++;
            StringBuilder line = new StringBuilder();
            line.append("size=").append(items.size()).append(" pins=").append(pins)
                    .append(" board=").append(Shuffle.onBoard ? 1 : 0);
            if (!items.isEmpty() && items.get(0) != null) {
                line.append(" first=").append(items.get(0).getClass().getName());
            }
            line.append(" from=");
            int shown = 0;
            for (StackTraceElement frame : new Throwable().getStackTrace()) {
                if (frame.getClassName().startsWith("app.pinshuffle")) continue;
                line.append(frame.getClassName()).append('.').append(frame.getMethodName()).append('<');
                if (++shown == 4) break;
            }
            synchronized (LISTS) {
                LISTS.add(line.toString());
                while (LISTS.size() > KEPT) LISTS.remove();
            }
        } catch (Throwable ignored) {
            // The report must never get in the way of the app.
        }
    }

    static void copy(Activity activity) {
        // Most useful first, since the end is what gets cut off if it is too long to paste.
        StringBuilder out = new StringBuilder("PIN SHUFFLE REPORT 1.5\nLAST SHUFFLE\n");
        out.append(Board.lastResult).append('\n');
        try {
            Board.describe(activity, out);
            out.append("SCROLLING VIEWS\n");
            views(activity.getWindow().getDecorView(), out);
        } catch (Throwable t) {
            out.append("failed: ").append(t).append('\n');
        }
        out.append("NEWEST LISTS\n");
        synchronized (LISTS) {
            int skip = Math.max(0, LISTS.size() - 15);
            for (String line : LISTS) {
                if (skip > 0) skip--;
                else out.append(line).append('\n');
            }
        }
        String text = out.length() > 14000 ? out.substring(0, 14000) : out.toString();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("Pin shuffle report", text));
    }

    private static void views(View view, StringBuilder out) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view.canScrollVertically(1) || view.canScrollVertically(-1)) {
            out.append("view");
            for (Class<?> at = view.getClass(); at != null && at != ViewGroup.class && at != View.class;
                    at = at.getSuperclass()) {
                out.append(' ').append(at.getName());
            }
            out.append(" children=").append(view instanceof ViewGroup ? ((ViewGroup) view).getChildCount() : 0)
                    .append('\n');
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) views(group.getChildAt(i), out);
        }
    }
}
