package io.github.offlineglass.hook.adapters.douyin;

import java.util.*;

/** Fixed-order projection and interruption-safe animation, with no Android dependencies. */
public final class DouyinTopTabMotion {
    public static final List<String> ORDERED_PINS = List.of(
        "homepage_mall",
        "homepage_groupon",
        "homepage_follow",
        "homepage_hot_container"
    );
    public static final Set<String> PINS = Set.copyOf(ORDERED_PINS);
    public record Point(String id, float center, float alpha) {}
    public record Frame(List<Point> points, float menuCenter, float selectionCenter, float slots, boolean moving) {}
    private List<String> target = List.of();
    private List<String> nativeOrder = List.of();
    private String selected = "";
    private final Map<String, Point> start = new LinkedHashMap<>();
    private long began;
    private boolean initialized;
    private float fromSlots, fromSelection;
    private static final float DURATION = 240f;

    public static List<String> project(List<String> fixedOrder, String current) {
        if (new HashSet<>(fixedOrder).size() != fixedOrder.size()) throw new IllegalArgumentException("Duplicate native tab identity");
        if (fixedOrder.isEmpty()) throw new IllegalArgumentException("Required native home tabs unavailable");
        return List.copyOf(fixedOrder);
    }
    public boolean target(List<String> order, String current, long now) {
        String nextSelected = current == null ? "" : current;
        if (initialized && nativeOrder.equals(order) && selected.equals(nextSelected)) return false;
        List<String> next = project(order, nextSelected);
        nativeOrder = List.copyOf(order);
        if (initialized && target.equals(next) && selected.equals(nextSelected)) return false;
        Frame previous = initialized ? frame(now) : null;
        target = List.copyOf(next); selected = nextSelected; began = now;
        start.clear();
        int selectedIndex = target.indexOf(selected);
        float targetSelection = selectedIndex >= 0 ? (selectedIndex + .5f) / target.size() : -1f;
        if (previous != null) {
            for (Point point : previous.points()) start.put(point.id(), point);
            fromSlots = previous.slots();
            fromSelection = previous.selectionCenter() >= 0f ? previous.selectionCenter() : targetSelection;
        } else {
            fromSlots = target.size();
            fromSelection = targetSelection;
            for (int i = 0; i < target.size(); i++) {
                start.put(target.get(i), new Point(target.get(i), (i + .5f) / fromSlots, 1f));
            }
            began = now - (long) DURATION;
        }
        initialized = true;
        return true;
    }
    private static float mix(float a, float b, float t) { return a + (b - a) * t; }
    public Frame frame(long now) {
        if (!initialized || target.isEmpty()) return new Frame(List.of(), 0f, -1f, 4f, false);
        float t = Math.max(0f, Math.min(1f, (now - began) / DURATION));
        float eased = t * t * (3f - 2f * t), count = target.size();
        List<Point> points = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>(start.keySet()); ids.addAll(target);
        for (String id : ids) {
            int index = target.indexOf(id);
            Point old = start.get(id);
            float end = index < 0 ? old.center() : (index + .5f) / count;
            if (old == null) old = new Point(id, end, 0f);
            float alpha = mix(old.alpha(), index < 0 ? 0f : 1f, eased);
            if (index >= 0 || t < 1f) points.add(new Point(id, mix(old.center(), end, eased), alpha));
        }
        int selectedIndex = target.indexOf(selected);
        float selection = selectedIndex >= 0
            ? mix(fromSelection >= 0f ? fromSelection : (selectedIndex + .5f) / count, (selectedIndex + .5f) / count, eased)
            : -1f;
        return new Frame(List.copyOf(points), 0f, selection, mix(fromSlots, count, eased), t < 1f);
    }
    public List<String> visible() { return target; }
}
