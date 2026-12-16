package app.pinshuffle.extension;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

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
        StringBuilder out = new StringBuilder("PIN SHUFFLE REPORT\nLISTS\n");
        synchronized (LISTS) {
            for (String line : LISTS) out.append(line).append('\n');
        }
        out.append("LAST SHUFFLE\n").append(Board.lastResult).append('\n');
        out.append("SCROLLING VIEWS\n");
        try {
            views(activity.getWindow().getDecorView(), out);
        } catch (Throwable t) {
            out.append("failed: ").append(t).append('\n');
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
            pinLists(view, out);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) views(group.getChildAt(i), out);
        }
    }

    private static final class Node {
        final Object value;
        final String path;
        final int depth;

        Node(Object value, String path, int depth) {
            this.value = value;
            this.path = path;
            this.depth = depth;
        }
    }

    /** Looks through what the view holds for the lists that contain its pins. */
    private static void pinLists(View view, StringBuilder out) {
        Map<Object, Boolean> seen = new IdentityHashMap<>();
        ArrayDeque<Node> queue = new ArrayDeque<>();
        queue.add(new Node(view, "view", 0));
        int visited = 0;
        int found = 0;
        while (!queue.isEmpty() && visited < 4000 && found < 15) {
            Node node = queue.remove();
            if (seen.put(node.value, true) != null) continue;
            visited++;
            try {
                List<Object> children = null;
                if (node.value instanceof Collection) {
                    children = new ArrayList<>((Collection<?>) node.value);
                } else if (node.value instanceof Map) {
                    children = new ArrayList<>(((Map<?, ?>) node.value).values());
                } else if (node.value instanceof Object[]) {
                    int length = Array.getLength(node.value);
                    children = new ArrayList<>(length);
                    for (int i = 0; i < length; i++) children.add(Array.get(node.value, i));
                }
                if (children != null) {
                    int pins = 0;
                    for (Object child : children) if (Shuffle.pinId(child) != null) pins++;
                    if (pins > 0) {
                        out.append("  list size=").append(children.size()).append(" pins=").append(pins)
                                .append(" type=").append(node.value.getClass().getName())
                                .append(" at ").append(node.path).append('\n');
                        found++;
                        continue;
                    }
                    for (Object child : children) add(queue, child, node.path + "[]", node.depth + 1);
                    continue;
                }
                for (Class<?> at = node.value.getClass(); at != null && at != Object.class && at != View.class
                        && at != ViewGroup.class; at = at.getSuperclass()) {
                    for (Field field : at.getDeclaredFields()) {
                        if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                        field.setAccessible(true);
                        add(queue, field.get(node.value),
                                node.path + ">" + at.getName() + "#" + field.getName(), node.depth + 1);
                    }
                }
            } catch (Throwable ignored) {
                // Some objects can't be opened; the rest still can.
            }
        }
    }

    private static void add(ArrayDeque<Node> queue, Object value, String path, int depth) {
        if (value == null || depth > 7 || value instanceof View || value instanceof Context
                || value instanceof String || value instanceof Number) return;
        queue.add(new Node(value, path, depth));
    }
}
