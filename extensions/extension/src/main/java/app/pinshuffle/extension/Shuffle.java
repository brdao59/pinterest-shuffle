package app.pinshuffle.extension;

import android.content.Context;
import android.content.SharedPreferences;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class Shuffle {
    private Shuffle() {}

    private static final String KEY = "seed";

    private static volatile Context context;
    /** 0 means Pinterest's normal order. Saved, so the order survives closing the app. */
    private static volatile long seed;
    /** Set by ShuffleButton while a board is on screen, so other screens are left alone. */
    static volatile boolean onBoard;
    /** Where each pin came in Pinterest's own order, so that order can be put back. */
    private static final Map<String, Integer> ORIGINAL = new ConcurrentHashMap<>();
    private static final AtomicInteger NEXT = new AtomicInteger();
    /** Pins seen since Load all was last tapped. */
    static final Set<String> LOADED = ConcurrentHashMap.newKeySet();

    private static final Map<Class<?>, Field[]> PIN_FIELDS = new ConcurrentHashMap<>();
    private static final Field[] NOT_A_PIN = new Field[0];

    static void load(Context app) {
        context = app;
        seed = preferences().getLong(KEY, 0);
    }

    private static SharedPreferences preferences() {
        return context.getSharedPreferences("pin_shuffle", Context.MODE_PRIVATE);
    }

    static void newOrder() {
        long next = new SecureRandom().nextLong();
        set(next == 0 ? 1 : next);
    }

    static void normalOrder() {
        set(0);
    }

    static boolean shuffled() {
        return seed != 0;
    }

    /** Remembers these pins and the order Pinterest had them in. */
    static void note(List<String> ids) {
        for (String id : ids) {
            ORIGINAL.computeIfAbsent(id, key -> NEXT.getAndIncrement());
            LOADED.add(id);
        }
    }

    private static void set(long value) {
        seed = value;
        preferences().edit().putLong(KEY, value).apply();
    }

    /** Called by the patched app with each page of items, so new pages arrive already mixed. */
    public static List<?> filter(List<?> items) {
        try {
            if (!onBoard || items == null) return items;
            List<String> ids = new ArrayList<>();
            for (Object item : items) {
                String id = pinId(item);
                if (id != null) ids.add(id);
            }
            note(ids);
            if (seed == 0 || ids.size() < 2) return items;
            List<Object> result = new ArrayList<>(items);
            arrange(result);
            return result;
        } catch (Throwable t) {
            return items;
        }
    }

    /**
     * Reorders the pins in a list, leaving anything else where it was. A pin's rank comes from the
     * seed and its id, so every copy of a list ends up in the same order. With no seed the pins go
     * back to Pinterest's order.
     */
    static void arrange(List<Object> items) throws IllegalAccessException {
        arrange(items, false);
    }

    /** With unwrap set, an item that holds a pin counts as that pin, for lists of cells rather than pins. */
    static void arrange(List<Object> items, boolean unwrap) throws IllegalAccessException {
        long current = seed;
        List<Integer> places = new ArrayList<>();
        List<Ranked> pins = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            String id = unwrap ? idOf(item) : pinId(item);
            if (id == null) continue;
            places.add(i);
            long rank = current != 0 ? rank(current, id) : ORIGINAL.getOrDefault(id, Integer.MAX_VALUE);
            pins.add(new Ranked(item, rank));
        }
        if (pins.size() < 2) return;
        Collections.sort(pins, Comparator.comparingLong(pin -> pin.rank));
        for (int i = 0; i < places.size(); i++) items.set(places.get(i), pins.get(i).item);
    }

    private static final class Ranked {
        final Object item;
        final long rank;

        Ranked(Object item, long rank) {
            this.item = item;
            this.rank = rank;
        }
    }

    private static long rank(long seed, String id) {
        long hash = seed;
        for (int i = 0; i < id.length(); i++) hash = (hash ^ id.charAt(i)) * 0x100000001b3L;
        hash = (hash ^ (hash >>> 30)) * 0xbf58476d1ce4e5b9L;
        hash = (hash ^ (hash >>> 27)) * 0x94d049bb133111ebL;
        return hash ^ (hash >>> 31);
    }

    private static final Map<Class<?>, Field[]> WRAPPER_FIELDS = new ConcurrentHashMap<>();

    /** The id of the pin, or of the pin an item directly holds; null for anything else. */
    static String idOf(Object item) throws IllegalAccessException {
        if (item == null) return null;
        String id = pinId(item);
        if (id != null) return id;
        for (Field field : WRAPPER_FIELDS.computeIfAbsent(item.getClass(), Shuffle::wrapperFields)) {
            id = pinId(field.get(item));
            if (id != null) return id;
        }
        return null;
    }

    private static Field[] wrapperFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> at = type; at != null && at != Object.class; at = at.getSuperclass()) {
            String name = at.getName();
            if (name.startsWith("java.") || name.startsWith("android.") || name.startsWith("kotlin.")) break;
            for (Field field : at.getDeclaredFields()) {
                Class<?> kind = field.getType();
                if (Modifier.isStatic(field.getModifiers()) || kind.isPrimitive() || kind == String.class
                        || Number.class.isAssignableFrom(kind) || android.view.View.class.isAssignableFrom(kind)
                        || kind.isArray() || fields.size() >= 12) continue;
                field.setAccessible(true);
                fields.add(field);
            }
        }
        return fields.toArray(new Field[0]);
    }

    /** The pin's id, or null when the item isn't a pin. */
    static String pinId(Object item) throws IllegalAccessException {
        if (item == null) return null;
        Field[] fields = PIN_FIELDS.computeIfAbsent(item.getClass(), Shuffle::findPinFields);
        if (fields == NOT_A_PIN) return null;
        Object id = fields[0].get(item);
        return id instanceof String ? (String) id : null;
    }

    /**
     * Pinterest renames its classes and fields, but each field still carries the name the server
     * uses in an annotation. A pin is the model that has both "id" and "grid_title".
     */
    private static Field[] findPinFields(Class<?> type) {
        Field id = null;
        boolean title = false;
        for (Class<?> at = type; at != null && at != Object.class; at = at.getSuperclass()) {
            for (Field field : at.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                String name = serverName(field);
                if ("grid_title".equals(name)) title = true;
                if (id == null && "id".equals(name)) {
                    field.setAccessible(true);
                    id = field;
                }
            }
        }
        return title && id != null ? new Field[] {id} : NOT_A_PIN;
    }

    private static String serverName(Field field) {
        for (Annotation annotation : field.getDeclaredAnnotations()) {
            try {
                Method value = annotation.annotationType().getDeclaredMethod("value");
                if (value.getReturnType() == String.class) return (String) value.invoke(annotation);
            } catch (Exception notTheNameAnnotation) {
                // Another kind of annotation.
            }
        }
        return null;
    }
}
