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
            if (changed > 0) {
                for (Observable<?> watched : found.watched) redrawn += redraw(watched);
            }
            lastResult = "lists=" + found.lists.size() + " changed=" + changed + " pins=" + pins.size()
                    + " redrawn=" + redrawn;
            return redrawn > 0 ? pins.size() : 0;
        } catch (Throwable t) {
            lastResult = "failed: " + t;
            return 0;
        }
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

    private static void views(View view, ArrayDeque<Object[]> queue) {
        if (view.getVisibility() != View.VISIBLE) return;
        queue.add(new Object[] {view, 0});
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) views(group.getChildAt(i), queue);
        }
    }

    private static Found find(Activity activity) {
        Found found = new Found();
        ArrayDeque<Object[]> queue = new ArrayDeque<>();
        views(activity.getWindow().getDecorView(), queue);
        Map<Object, Boolean> seen = new IdentityHashMap<>();
        int visited = 0;
        while (!queue.isEmpty() && visited < MOST_OBJECTS) {
            Object[] next = queue.remove();
            Object value = next[0];
            int depth = (Integer) next[1] + 1;
            if (seen.put(value, true) != null) continue;
            visited++;
            try {
                if (value instanceof Observable) found.watched.add((Observable<?>) value);
                Collection<?> children = null;
                if (value instanceof Collection) children = (Collection<?>) value;
                else if (value instanceof Map) children = ((Map<?, ?>) value).values();
                else if (value instanceof Object[]) children = Arrays.asList((Object[]) value);
                if (children != null) {
                    boolean pins = false;
                    for (Object child : children) {
                        if (Shuffle.pinId(child) != null) pins = true;
                        else add(queue, child, depth);
                    }
                    if (pins && (value instanceof List || value instanceof Object[])) found.lists.add(value);
                    // Observable keeps its observers in a list; those are handled by redraw().
                    continue;
                }
                for (Class<?> at = value.getClass(); at != null && at != Object.class && at != View.class
                        && at != ViewGroup.class; at = at.getSuperclass()) {
                    for (Field field : at.getDeclaredFields()) {
                        if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                        field.setAccessible(true);
                        add(queue, field.get(value), depth);
                    }
                }
            } catch (Throwable ignored) {
                // Some objects can't be opened; the rest still can.
            }
        }
        return found;
    }

    private static void add(ArrayDeque<Object[]> queue, Object value, int depth) {
        if (value == null || depth > DEEPEST || value instanceof View || value instanceof Context
                || value instanceof String || value instanceof Number || value instanceof Class
                || value instanceof Thread || value instanceof ClassLoader) return;
        queue.add(new Object[] {value, depth});
    }
}
