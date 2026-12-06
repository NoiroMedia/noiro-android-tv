package tv.noiro.launcher;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/** Named snapshots of the local source filter, in TV menu order. */
final class StreamFilterPresets {
    static final int LIMIT = 8;
    static final int NAME_LIMIT = 32;

    enum SaveResult { SAVED, INVALID_NAME, NAME_IN_USE, LIMIT_REACHED }

    static final class Preset {
        final String name;
        final StreamFilter filter;

        Preset(String name, StreamFilter filter) {
            this.name = name;
            this.filter = filter;
        }
    }

    private final LinkedHashMap<String, Preset> values = new LinkedHashMap<>();

    List<Preset> entries() { return new ArrayList<>(values.values()); }

    Preset get(String name) { return values.get(key(name)); }

    SaveResult add(String name, StreamFilter filter) {
        String label = name.trim();
        if (label.isEmpty() || label.length() > NAME_LIMIT || name.chars().anyMatch(Character::isISOControl))
            return SaveResult.INVALID_NAME;
        String key = key(label);
        if (values.containsKey(key)) return SaveResult.NAME_IN_USE;
        if (values.size() >= LIMIT) return SaveResult.LIMIT_REACHED;
        values.put(key, new Preset(label, filter));
        return SaveResult.SAVED;
    }

    boolean replace(String name, StreamFilter filter) {
        String key = key(name);
        Preset selected = values.get(key);
        if (selected == null) return false;
        values.put(key, new Preset(selected.name, filter));
        return true;
    }

    boolean remove(String name) { return values.remove(key(name)) != null; }

    private static String key(String name) { return name.trim().toLowerCase(Locale.ROOT); }
}
