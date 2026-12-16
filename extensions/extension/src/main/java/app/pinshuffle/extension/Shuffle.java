package app.pinshuffle.extension;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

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

public final class Shuffle {
    private Shuffle() {}

    private static final String KEY = "seed";

    private static volatile Context context;
    /** 0 means Pinterest's normal order. Saved, so the order survives closing the app. */
    private static volatile long seed;
    /** Set by ShuffleButton while a board is on screen, so other screens are left alone. */
    static volatile boolean onBoard;
    /** Ids of the pins reordered since the last tap. */
    private static final Set<String> SHUFFLED = ConcurrentHashMap.newKeySet();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable ANNOUNCE = () -> Toast.makeText(context,
            "Shuffled " + SHUFFLED.size() + " pins so far", Toast.LENGTH_SHORT).show();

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
        SHUFFLED.clear();
    }

    static void normalOrder() {
        set(0);
        MAIN.removeCallbacks(ANNOUNCE);
    }

    private static void set(long value) {
        seed = value;
        preferences().edit().putLong(KEY, value).apply();
    }

    /**
     * Called by the patched app with each page of items. Pins trade places among themselves;
     * anything else stays where it was. A pin's rank comes from the seed and its id, so sorting
     * the same list twice gives the same order.
     */
    public static List<?> filter(List<?> items) {
        try {
            Report.saw(items);
            long current = seed;
            if (current == 0 || !onBoard || items == null || items.size() < 2) return items;
            List<Integer> places = new ArrayList<>();
            List<Ranked> pins = new ArrayList<>();
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                Object item = items.get(i);
                String id = pinId(item);
                if (id == null) continue;
                places.add(i);
                ids.add(id);
                pins.add(new Ranked(item, rank(current, id)));
            }
            if (pins.size() < 2) return items;
            Collections.sort(pins, Comparator.comparingLong(pin -> pin.rank));
            List<Object> result = new ArrayList<>(items);
            for (int i = 0; i < places.size(); i++) result.set(places.get(i), pins.get(i).item);
            announce(ids);
            return result;
        } catch (Throwable t) {
            return items;
        }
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

    /** Waits for the batches to stop arriving, then says how many different pins were reordered. */
    private static void announce(List<String> ids) {
        if (!SHUFFLED.addAll(ids)) return;
        MAIN.removeCallbacks(ANNOUNCE);
        MAIN.postDelayed(ANNOUNCE, 1200);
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
