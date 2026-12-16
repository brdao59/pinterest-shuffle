package app.pinshuffle.extension;

import android.app.Activity;
import android.content.Context;
import android.database.DataSetObserver;
import android.database.Observable;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the pins that are already loaded on screen. Pinterest renames its classes, so instead of
 * naming them this starts at the visible views and looks through what they hold for lists of pins.
 */
final class Board {
    private Board() {}

    private static final int MOST_OBJECTS = 40000;
    private static final int DEEPEST = 9;

    static volatile String lastResult = "none";

    private static final class Found {
        final List<Object> lists = new ArrayList<>();
        final List<Observable<?>> watched = new ArrayList<>();
        /** The list views' adapters, which hand out the pins to draw. */
        final List<Object> adapters = new ArrayList<>();
        /** How pins were reached, with how many times. Only used by the report. */
        final Map<String, Integer> paths = new LinkedHashMap<>();
    }

    private static final class Node {
        final Object value;
        final Node parent;
        final String step;
        final int depth;

        Node(Object value, Node parent, String step) {
            this.value = value;
            this.parent = parent;
            this.step = step;
            this.depth = parent == null ? 0 : parent.depth + 1;
        }

        String path() {
            return parent == null ? value.getClass().getName() : parent.path() + step;
        }
    }

    /** Where the pins are and who watches them, as class and field names only. */
    static void describe(Activity activity, StringBuilder out) {
        Found found = find(activity);
        out.append("PIN PATHS\n");
        int shown = 0;
        for (Map.Entry<String, Integer> path : found.paths.entrySet()) {
            out.append(path.getValue()).append("x ").append(path.getKey()).append('\n');
            if (++shown == 30) break;
        }
        out.append("WATCHERS\n");
        Set<String> watchers = new LinkedHashSet<>();
        for (Observable<?> watched : found.watched) {
            try {
                Field field = Observable.class.getDeclaredField("mObservers");
                field.setAccessible(true);
                for (Object observer : (Collection<?>) field.get(watched)) {
                    StringBuilder line = new StringBuilder(watched.getClass().getName())
                            .append(" -> ").append(observer.getClass().getName())
                            .append(belongsToView(observer.getClass()) ? " (view)" : "");
                    for (Method method : observer.getClass().getDeclaredMethods()) {
                        if (method.getParameterTypes().length == 0) line.append(' ').append(method.getName());
                    }
                    watchers.add(line.toString());
                }
            } catch (Throwable t) {
                watchers.add("failed: " + t);
            }
        }
        shown = 0;
        for (String line : watchers) {
            out.append(line).append('\n');
            if (++shown == 20) break;
        }
    }

    /** Adds the pins loaded right now to Shuffle.LOADED. */
    static void count(Activity activity) {
        try {
            for (Object list : find(activity).lists) Shuffle.note(ids(asList(list)));
        } catch (Throwable ignored) {
            // The count is only for show.
        }
    }

    /** Puts the loaded pins in the current order and redraws. Returns how many pins were involved. */
    static int reorder(Activity activity) {
        try {
            Found found = find(activity);
            Set<String> pins = new HashSet<>();
            int changed = 0;
            for (Object holder : found.lists) {
                try {
                    List<Object> list = asList(holder);
                    Shuffle.note(ids(list));
                    Shuffle.arrange(list);
                    pins.addAll(ids(list));
                    changed++;
                } catch (UnsupportedOperationException readOnly) {
                    // A read-only copy; the list behind it is found separately.
                }
            }
            int redrawn = 0;
            int told = 0;
            if (changed > 0) {
                for (Object adapter : found.adapters) told += notifyAdapter(adapter);
                for (Observable<?> watched : found.watched) redrawn += redraw(watched);
            }
            lastLists = found.lists;
            lastResult = "lists=" + found.lists.size() + " changed=" + changed + " pins=" + pins.size()
                    + " adapters=" + found.adapters.size() + " told=" + told + " redrawn=" + redrawn;
            return changed > 0 ? pins.size() : 0;
        } catch (Throwable t) {
            lastResult = "failed: " + t;
            return 0;
        }
    }

    private static List<Object> lastLists = new ArrayList<>();

    /** Notes for the report whether Pinterest left the new order in place. */
    static void checkKept() {
        int kept = 0;
        for (Object holder : lastLists) {
            try {
                List<Object> list = asList(holder);
                List<Object> expected = new ArrayList<>(list);
                Shuffle.arrange(expected);
                boolean same = true;
                for (int i = 0; i < list.size(); i++) same &= list.get(i) == expected.get(i);
                if (same) kept++;
            } catch (Throwable ignored) {
                // Counts as not kept.
            }
        }
        lastResult += " kept=" + kept + "/" + lastLists.size();
    }

    /** The class at the bottom of an adapter's family is the one holding its list of watchers. */
    private static Class<?> adapterBase(Object value) {
        Class<?> base = value.getClass();
        while (base.getSuperclass() != null && base.getSuperclass() != Object.class) base = base.getSuperclass();
        if (base == value.getClass() || base.getName().startsWith("java.") || base.getName().startsWith("android.")) {
            return null;
        }
        for (Field field : base.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
            try {
                field.setAccessible(true);
                if (field.get(value) instanceof Observable) return base;
            } catch (Throwable ignored) {
                // Not readable.
            }
        }
        return null;
    }

    /** Calls the adapter's own "my data changed" method: the one in its base that takes nothing. */
    private static int notifyAdapter(Object adapter) {
        int told = 0;
        for (Method method : adapterBase(adapter).getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || Modifier.isAbstract(method.getModifiers())
                    || method.getParameterTypes().length != 0 || method.getReturnType() != void.class) continue;
            try {
                method.setAccessible(true);
                method.invoke(adapter);
                told++;
            } catch (Throwable ignored) {
                // Try the others.
            }
        }
        return told;
    }

    /**
     * Hands the list view its own adapter again, which makes it throw away every cell and draw the
     * list from the start. The pins stay loaded, since the adapter is the one that holds them.
     * The method's name is changed in Pinterest, so it is found by what it takes.
     */
    static int reset(View list) {
        int reset = 0;
        try {
            Class<?> recycler = list.getClass();
            while (recycler != null && !recycler.getName().equals("androidx.recyclerview.widget.RecyclerView")) {
                recycler = recycler.getSuperclass();
            }
            if (recycler == null) return 0;
            for (Field field : recycler.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                field.setAccessible(true);
                Object adapter = field.get(list);
                Class<?> base = adapter == null || adapter instanceof View ? null : adapterBase(adapter);
                if (base == null || field.getType() != base) continue;
                for (Method method : recycler.getDeclaredMethods()) {
                    if (Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class
                            || method.getParameterTypes().length != 1 || method.getParameterTypes()[0] != base) {
                        continue;
                    }
                    method.setAccessible(true);
                    method.invoke(list, adapter);
                    reset++;
                }
                break;
            }
        } catch (Throwable t) {
            lastResult += " resetFailed=" + t;
        }
        lastResult += " reset=" + reset;
        return reset;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object holder) {
        return holder instanceof Object[] ? Arrays.asList((Object[]) holder) : (List<Object>) holder;
    }

    private static List<String> ids(List<Object> list) throws IllegalAccessException {
        List<String> ids = new ArrayList<>();
        for (Object item : list) {
            String id = Shuffle.pinId(item);
            if (id != null) ids.add(id);
        }
        return ids;
    }

    /** Tells the views watching a list that it changed, so they draw it again. */
    private static int redraw(Observable<?> watched) {
        int redrawn = 0;
        try {
            Field field = Observable.class.getDeclaredField("mObservers");
            field.setAccessible(true);
            for (Object observer : new ArrayList<>((Collection<?>) field.get(watched))) {
                if (observer instanceof DataSetObserver) {
                    ((DataSetObserver) observer).onChanged();
                    redrawn++;
                } else if (belongsToView(observer.getClass())) {
                    // The list view's own observer. Its method names are changed, but the one that
                    // means "everything changed" is among those that take nothing.
                    for (Method method : observer.getClass().getDeclaredMethods()) {
                        if (Modifier.isStatic(method.getModifiers()) || method.getParameterTypes().length != 0
                                || method.getReturnType() != void.class) continue;
                        method.setAccessible(true);
                        method.invoke(observer);
                        redrawn++;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Leave this one as it is.
        }
        return redrawn;
    }

    private static boolean belongsToView(Class<?> type) {
        for (Field field : type.getDeclaredFields()) {
            if (View.class.isAssignableFrom(field.getType())) return true;
        }
        return false;
    }

    private static void views(View view, ArrayDeque<Node> queue) {
        if (view.getVisibility() != View.VISIBLE) return;
        queue.add(new Node(view, null, ""));
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) views(group.getChildAt(i), queue);
        }
    }

    private static Found find(Activity activity) {
        Found found = new Found();
        ArrayDeque<Node> queue = new ArrayDeque<>();
        views(activity.getWindow().getDecorView(), queue);
        Map<Object, Boolean> seen = new IdentityHashMap<>();
        int visited = 0;
        while (!queue.isEmpty() && visited < MOST_OBJECTS) {
            Node node = queue.remove();
            Object value = node.value;
            if (seen.put(value, true) != null) continue;
            visited++;
            try {
                if (value instanceof Observable) found.watched.add((Observable<?>) value);
                if (adapterBase(value) != null) found.adapters.add(value);
                if (Shuffle.pinId(value) != null) {
                    found.paths.merge(node.path(), 1, Integer::sum);
                    continue;
                }
                Collection<?> children = null;
                if (value instanceof Collection) children = (Collection<?>) value;
                else if (value instanceof Map) children = ((Map<?, ?>) value).values();
                else if (value instanceof Object[]) children = Arrays.asList((Object[]) value);
                if (children != null) {
                    int pins = 0;
                    for (Object child : children) {
                        if (Shuffle.pinId(child) != null) pins++;
                        else add(queue, child, node, "[]");
                    }
                    if (pins > 0) {
                        found.paths.merge(node.path() + " = " + value.getClass().getName() + " size "
                                + children.size() + " pins " + pins, 1, Integer::sum);
                        if (value instanceof List || value instanceof Object[]) found.lists.add(value);
                    }
                    // Observable keeps its observers in a list; those are handled by redraw().
                    continue;
                }
                for (Class<?> at = value.getClass(); at != null && at != Object.class && at != View.class
                        && at != ViewGroup.class; at = at.getSuperclass()) {
                    for (Field field : at.getDeclaredFields()) {
                        if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                        field.setAccessible(true);
                        add(queue, field.get(value), node, ">" + at.getName() + "#" + field.getName());
                    }
                }
            } catch (Throwable ignored) {
                // Some objects can't be opened; the rest still can.
            }
        }
        return found;
    }

    private static void add(ArrayDeque<Node> queue, Object value, Node parent, String step) {
        if (value == null || parent.depth >= DEEPEST || value instanceof View || value instanceof Context
                || value instanceof String || value instanceof Number || value instanceof Class
                || value instanceof Thread || value instanceof ClassLoader) return;
        queue.add(new Node(value, parent, step));
    }
}
