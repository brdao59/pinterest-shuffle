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
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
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
        /** The objects holding the pin lists, and what holds those. */
        final Map<Object, Boolean> sources = new IdentityHashMap<>();
    }

    private static final class Node {
        final Object value;
        final Node parent;
        final String step;
        final int depth;
        Field via;

        Node(Object value, Node parent, String step) {
            this.value = value;
            this.parent = parent;
            this.step = step;
            this.depth = parent == null ? 0 : parent.depth + 1;
        }

        String path() {
            return parent == null ? shortName(value.getClass()) : parent.path() + step;
        }
    }

    /** A list the list view's adapter draws from. */
    private static final class Hit {
        final Object list;
        final Node node;

        Hit(Object list, Node node) {
            this.list = list;
            this.node = node;
        }
    }

    private static final int ADAPTER_OBJECTS = 80000;
    private static final int ADAPTER_DEPTH = 7;

    private static void recyclers(View view, List<View> out) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (BoardLoader.isRecycler(view)) out.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) recyclers(group.getChildAt(i), out);
        }
    }

    /**
     * Looks through each list view's adapter for the lists it draws from. These can hold cells that
     * wrap pins rather than the pins themselves, which is why the pin lists found from the screen
     * alone were not the ones being drawn. Notes, when asked for, say what was found.
     */
    @SuppressWarnings("unchecked")
    private static List<Hit> searchAdapters(Activity activity, List<String> notes) {
        List<Hit> hits = new ArrayList<>();
        List<View> views = new ArrayList<>();
        recyclers(activity.getWindow().getDecorView(), views);
        Map<Object, Boolean> seen = new IdentityHashMap<>();
        ArrayDeque<Node> queue = new ArrayDeque<>();
        for (View view : views) {
            for (Class<?> at = view.getClass(); at != null && at != View.class && at != ViewGroup.class
                    && at != Object.class; at = at.getSuperclass()) {
                for (Field field : at.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                    try {
                        field.setAccessible(true);
                        Object value = field.get(view);
                        if (value == null || value instanceof View || adapterBase(value) == null) continue;
                        Node root = new Node(value, null, "");
                        queue.add(root);
                        if (notes != null) notes.add("adapter " + value.getClass().getName() + " in "
                                + view.getClass().getName() + "#" + field.getName());
                    } catch (Throwable ignored) {
                        // Not readable.
                    }
                }
            }
        }
        int visited = 0;
        while (!queue.isEmpty() && visited < ADAPTER_OBJECTS) {
            Node node = queue.remove();
            Object value = node.value;
            if (seen.put(value, true) != null) continue;
            visited++;
            try {
                if (Shuffle.pinId(value) != null) continue;
                List<Object> items = value instanceof List ? (List<Object>) value
                        : value instanceof Object[] ? Arrays.asList((Object[]) value) : null;
                if (items != null) {
                    int sample = 0;
                    int pins = 0;
                    for (Object item : items) {
                        if (item == null) continue;
                        sample++;
                        if (Shuffle.idOf(item) != null) pins++;
                    }
                    if (pins >= 2 && pins * 2 >= sample) {
                        hits.add(new Hit(value, node));
                        if (notes != null) notes.add("list " + items.size() + " pins " + pins + " "
                                + value.getClass().getName() + " at " + node.path());
                        continue;
                    }
                    if (notes != null && items.size() >= 30) {
                        Object first = null;
                        for (Object item : items) if (item != null) { first = item; break; }
                        notes.add("other " + items.size() + " " + value.getClass().getName() + " at " + node.path()
                                + (first == null ? "" : " of " + describeItem(first)));
                    }
                    int added = 0;
                    for (Object item : items) {
                        addTo(queue, item, node, "[]", null, ADAPTER_DEPTH);
                        if (++added >= 200) break;
                    }
                    continue;
                }
                if (value instanceof Collection || value instanceof Map) {
                    Collection<?> children = value instanceof Map ? ((Map<?, ?>) value).values() : (Collection<?>) value;
                    int added = 0;
                    for (Object child : children) {
                        addTo(queue, child, node, "{}", null, ADAPTER_DEPTH);
                        if (++added >= 200) break;
                    }
                    continue;
                }
                for (Class<?> at = value.getClass(); ours(at) && at != View.class; at = at.getSuperclass()) {
                    for (Field field : at.getDeclaredFields()) {
                        if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                        field.setAccessible(true);
                        addTo(queue, field.get(value), node, ">" + shortName(at) + "#" + field.getName(), field,
                                ADAPTER_DEPTH);
                    }
                }
            } catch (Throwable ignored) {
                // Some objects can't be opened; the rest still can.
            }
        }
        return hits;
    }

    private static String describeItem(Object item) {
        StringBuilder text = new StringBuilder(item.getClass().getName()).append('{');
        int shown = 0;
        for (Class<?> at = item.getClass(); ours(at) && shown < 8; at = at.getSuperclass()) {
            for (Field field : at.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && shown++ < 8) {
                    text.append(field.getName()).append(':').append(shortName(field.getType())).append(' ');
                }
            }
        }
        return text.append('}').toString();
    }

    private static void addTo(ArrayDeque<Node> queue, Object value, Node parent, String step, Field via, int limit) {
        if (value == null || parent.depth >= limit || value instanceof View || value instanceof Context
                || value instanceof String || value instanceof Number || value instanceof Class
                || value instanceof Thread || value instanceof ClassLoader || value instanceof Enum) return;
        Node node = new Node(value, parent, step);
        node.via = via;
        queue.add(node);
    }

    /** Puts a list's pins in the current order, even when the list can't be changed in place. */
    @SuppressWarnings("unchecked")
    private static boolean arrangeHit(Hit hit) throws IllegalAccessException {
        if (hit.list instanceof Object[]) {
            Shuffle.arrange(Arrays.asList((Object[]) hit.list), true);
            return true;
        }
        List<Object> list = (List<Object>) hit.list;
        try {
            Shuffle.arrange(list, true);
            return true;
        } catch (UnsupportedOperationException readOnly) {
            Node node = hit.node;
            if (node.via == null || node.parent == null || node.parent.value instanceof Collection
                    || !node.via.getType().isAssignableFrom(ArrayList.class)) {
                return false;
            }
            // Swap in an editable copy, in the field that held the read-only list.
            List<Object> copy = new ArrayList<>(list);
            Shuffle.arrange(copy, true);
            node.via.set(node.parent.value, copy);
            return true;
        }
    }

    /** How the screen gets its pins, as class, field and method names, sizes and positions only. */
    static void describe(Activity activity, StringBuilder out) {
        Found found = find(activity);
        List<List<String>> lists = new ArrayList<>();
        out.append("LISTS");
        for (Object holder : found.lists) {
            try {
                lists.add(ids(asList(holder)));
                out.append(' ').append(lists.size() - 1).append(':').append(lists.get(lists.size() - 1).size());
            } catch (Throwable ignored) {
                // Left out.
            }
        }
        out.append("\nCELLS top to bottom\n");
        List<Object[]> cells = new ArrayList<>();
        cells(activity.getWindow().getDecorView(), lists, cells);
        Collections.sort(cells, Comparator.comparingInt(cell -> (Integer) cell[0]));
        for (int i = 0; i < cells.size() && i < 14; i++) out.append(cells.get(i)[1]).append('\n');
        out.append("ADAPTER\n");
        List<String> notes = new ArrayList<>();
        searchAdapters(activity, notes);
        int shownNotes = 0;
        for (String note : notes) {
            out.append(note).append('\n');
            if (++shownNotes == 30) break;
        }
        out.append("CALLS\n");
        for (Object source : found.sources.keySet()) probe(source, lists, out);
        out.append("CLASSES\n");
        for (Object source : found.sources.keySet()) outline(source.getClass(), out);
    }

    /** Where a pin sits in each list. */
    private static String where(String id, List<List<String>> lists) {
        StringBuilder text = new StringBuilder("pin");
        for (int i = 0; i < lists.size(); i++) {
            int at = lists.get(i).indexOf(id);
            if (at >= 0) text.append(' ').append(i).append('#').append(at);
        }
        return text.toString();
    }

    private static void cells(View view, List<List<String>> lists, List<Object[]> cells) {
        if (view.getVisibility() != View.VISIBLE) return;
        for (Class<?> at = view.getClass(); at != null && at != View.class && at != ViewGroup.class
                && !at.getName().startsWith("android."); at = at.getSuperclass()) {
            for (Field field : at.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                try {
                    field.setAccessible(true);
                    String id = Shuffle.pinId(field.get(view));
                    if (id == null) continue;
                    int[] place = new int[2];
                    view.getLocationOnScreen(place);
                    cells.add(new Object[] {place[1], "y=" + place[1] + " x=" + place[0] + " "
                            + view.getClass().getName() + "#" + field.getName() + " " + where(id, lists)});
                } catch (Throwable ignored) {
                    // Not readable.
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) cells(group.getChildAt(i), lists, cells);
        }
    }

    private static boolean ours(Class<?> type) {
        return type != null && type != Object.class && !type.getName().startsWith("java.")
                && !type.getName().startsWith("android.");
    }

    /** Tries the getters, to learn which one hands out the pin at a position. */
    private static void probe(Object source, List<List<String>> lists, StringBuilder out) {
        if (source instanceof View) return;
        int lines = 0;
        for (Class<?> at = source.getClass(); ours(at); at = at.getSuperclass()) {
            for (Method method : at.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers()) || method.isBridge() || lines > 45) continue;
                Class<?>[] takes = method.getParameterTypes();
                Class<?> gives = method.getReturnType();
                String name = at.getName() + "." + method.getName();
                try {
                    method.setAccessible(true);
                    if (takes.length == 0 && gives == int.class) {
                        out.append(name).append("()=").append(method.invoke(source)).append('\n');
                    } else if (takes.length == 0 && List.class.isAssignableFrom(gives)) {
                        List<?> list = (List<?>) method.invoke(source);
                        if (list == null) continue;
                        out.append(name).append("() list ").append(list.size());
                        String id = list.isEmpty() ? null : Shuffle.pinId(list.get(0));
                        if (id != null) out.append(" first ").append(where(id, lists));
                        out.append('\n');
                    } else if (takes.length == 1 && takes[0] == int.class && !gives.isPrimitive()) {
                        out.append(name).append("(n):").append(gives.getName());
                        for (int n = 0; n < 3; n++) {
                            Object got = method.invoke(source, n);
                            String id = Shuffle.pinId(got);
                            out.append(" | ").append(id != null ? where(id, lists)
                                    : got == null ? "null" : got.getClass().getName());
                        }
                        out.append('\n');
                    } else {
                        continue;
                    }
                    lines++;
                } catch (Throwable t) {
                    out.append(name).append(" threw\n");
                    lines++;
                }
            }
        }
    }

    /** The names and shapes of a class's fields and methods. */
    private static void outline(Class<?> type, StringBuilder out) {
        for (Class<?> at = type; ours(at); at = at.getSuperclass()) {
            out.append("class ").append(at.getName()).append(':');
            for (Field field : at.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    out.append(' ').append(field.getName()).append(' ').append(shortName(field.getType())).append(';');
                }
            }
            out.append(" |");
            int shown = 0;
            for (Method method : at.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers()) || method.isBridge() || shown++ > 50) continue;
                out.append(' ').append(method.getName()).append('(');
                for (Class<?> takes : method.getParameterTypes()) out.append(shortName(takes)).append(',');
                out.append(')').append(shortName(method.getReturnType()));
            }
            out.append('\n');
        }
    }

    private static String shortName(Class<?> type) {
        String name = type.getName();
        return name.substring(name.lastIndexOf('.') + 1);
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
            List<Hit> hits = searchAdapters(activity, null);
            int fromAdapter = 0;
            for (Hit hit : hits) {
                try {
                    if (arrangeHit(hit)) {
                        fromAdapter++;
                        for (Object item : asList(hit.list)) {
                            String id = Shuffle.idOf(item);
                            if (id != null) pins.add(id);
                        }
                    }
                } catch (Throwable ignored) {
                    // Leave that list as it was.
                }
            }
            changed += fromAdapter;
            int redrawn = 0;
            if (changed > 0) {
                for (Observable<?> watched : found.watched) redrawn += redraw(watched);
            }
            lastLists = found.lists;
            lastResult = "lists=" + found.lists.size() + " adapterLists=" + hits.size() + "/" + fromAdapter
                    + " changed=" + changed + " pins=" + pins.size()
                    + " adapters=" + found.adapters.size() + " redrawn=" + redrawn;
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
                        if (value instanceof List || value instanceof Object[]) {
                            found.lists.add(value);
                            if (node.parent != null) {
                                found.sources.put(node.parent.value, true);
                                if (node.parent.parent != null) found.sources.put(node.parent.parent.value, true);
                            }
                        }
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
