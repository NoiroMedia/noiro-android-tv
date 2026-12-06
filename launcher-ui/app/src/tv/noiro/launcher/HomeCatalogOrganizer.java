package tv.noiro.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Device preferences for catalog rows. Continue Watching and linked Plex are separate. */
final class HomeCatalogOrganizer {
    private static final String PREFS = "home-catalog-organizer";
    private static final int LIMIT = 180;
    static final int NAME_LIMIT = 64;
    static final HomeCatalogOrganizer DEFAULT = new HomeCatalogOrganizer(
            Collections.emptyList(), Collections.emptySet(), Collections.emptyMap());

    private final List<String> order;
    private final Map<String, Integer> ranks = new LinkedHashMap<>();
    private final Set<String> hidden;
    private final Map<String, String> names;

    private HomeCatalogOrganizer(Collection<String> order, Collection<String> hidden, Map<String, String> names) {
        this.order = validKeys(order);
        this.hidden = new LinkedHashSet<>(validKeys(hidden));
        this.names = new LinkedHashMap<>(names);
        for (String slot : this.order) ranks.put(slot, ranks.size());
    }

    static boolean editable(String slot) {
        return slot != null && slot.length() <= 512 && !slot.matches("(?s).*\\p{Cntrl}.*")
                && (slot.equals("recommendations") || slot.startsWith("studio:row:")
                || slot.startsWith("studio:group:") || slot.startsWith("free:"));
    }

    static String scope(String stremioUid, String noiroId, String profile) {
        if (profile == null || !profile.matches("main|[a-f0-9]{32}")) return "";
        String owner = LoginPolicy.validUid(stremioUid) ? "stremio:" + stremioUid
                : noiroId != null && noiroId.matches("[A-Za-z0-9_-]{1,128}") ? "noiro:" + noiroId : "guest";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((owner + "\n" + profile).getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(64);
            for (byte part : digest) {
                key.append(Character.forDigit((part >>> 4) & 15, 16));
                key.append(Character.forDigit(part & 15, 16));
            }
            return key.toString();
        } catch (NoSuchAlgorithmException missing) {
            return "";
        }
    }

    static HomeCatalogOrganizer read(Context context, String scope) {
        if (scope.isEmpty()) return DEFAULT;
        try {
            JSONObject saved = new JSONObject(preferences(context).getString(scope, "{}"));
            return new HomeCatalogOrganizer(strings(saved.optJSONArray("order")), strings(saved.optJSONArray("hidden")),
                    names(saved.optJSONObject("names")));
        } catch (Exception malformed) {
            return DEFAULT;
        }
    }

    boolean save(Context context, String scope) {
        if (scope.isEmpty()) return false;
        SharedPreferences.Editor changes = preferences(context).edit();
        try {
            if (order.isEmpty() && hidden.isEmpty() && names.isEmpty()) changes.remove(scope);
            else {
                JSONObject labels = new JSONObject();
                for (Map.Entry<String, String> label : names.entrySet()) labels.put(label.getKey(), label.getValue());
                JSONObject saved = new JSONObject().put("order", new JSONArray(order)).put("hidden", new JSONArray(hidden))
                        .put("names", labels);
                changes.putString(scope, saved.toString());
            }
            changes.apply();
            return true;
        } catch (Exception unavailable) {
            return false;
        }
    }

    int compare(String first, String other) {
        return Integer.compare(ranks.getOrDefault(first, Integer.MAX_VALUE), ranks.getOrDefault(other, Integer.MAX_VALUE));
    }

    HomeCatalogOrganizer move(List<String> available, String slot, int offset) {
        if (offset != -1 && offset != 1) return this;
        int index = available.indexOf(slot);
        int destination = index + offset;
        if (index < 0 || destination < 0 || destination >= available.size()) return this;
        String other = available.get(destination);
        Set<String> remembered = new LinkedHashSet<>(order);
        remembered.addAll(validKeys(available));
        List<String> next = validKeys(remembered);
        int from = next.indexOf(slot), to = next.indexOf(other);
        if (from < 0 || to < 0) return this;
        Collections.swap(next, from, to);
        return new HomeCatalogOrganizer(next, hidden, names);
    }

    String displayName(String slot, String fallback) { return names.getOrDefault(slot, fallback); }

    boolean renamed(String slot) { return names.containsKey(slot); }

    HomeCatalogOrganizer rename(Collection<String> available, String slot, String title) {
        String name = cleanName(title);
        if (!editable(slot) || !available.contains(slot) || name == null) return this;
        Map<String, String> changed = new LinkedHashMap<>(names);
        if (name.isEmpty()) changed.remove(slot);
        else if (changed.containsKey(slot) || changed.size() < LIMIT) changed.put(slot, name);
        return new HomeCatalogOrganizer(order, hidden, changed);
    }

    boolean markedHidden(String slot) { return hidden.contains(slot); }

    boolean canHide(Collection<String> available, String slot) {
        for (String candidate : available) {
            if (editable(candidate) && !slot.equals(candidate) && !hidden.contains(candidate)) return true;
        }
        return false;
    }

    boolean hides(Collection<String> available, String slot) {
        if (!markedHidden(slot)) return false;
        String fallback = null;
        for (String candidate : available) {
            if (!editable(candidate)) continue;
            if (!hidden.contains(candidate)) return true;
            if (fallback == null || compare(candidate, fallback) < 0
                    || compare(candidate, fallback) == 0 && candidate.compareTo(fallback) < 0) fallback = candidate;
        }
        // If other sources go missing, a known catalog is still reachable.
        return !slot.equals(fallback);
    }

    HomeCatalogOrganizer visibility(Collection<String> available, String slot, boolean visible) {
        if (!editable(slot) || !available.contains(slot) || !visible && !canHide(available, slot)) return this;
        Set<String> next = new LinkedHashSet<>(hidden);
        if (visible) next.remove(slot);
        else if (next.size() < LIMIT) next.add(slot);
        return new HomeCatalogOrganizer(order, next, names);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static List<String> validKeys(Collection<String> keys) {
        Set<String> valid = new LinkedHashSet<>();
        for (String key : keys) {
            if (editable(key)) valid.add(key);
            if (valid.size() >= LIMIT) break;
        }
        return new ArrayList<>(valid);
    }

    private static List<String> strings(JSONArray rows) {
        List<String> keys = new ArrayList<>();
        for (int i = 0; rows != null && i < Math.min(LIMIT, rows.length()); i++) keys.add(rows.optString(i));
        return keys;
    }

    private static String cleanName(String title) {
        String trimmed = title.trim();
        return trimmed.length() > NAME_LIMIT || trimmed.matches("(?s).*\\p{Cntrl}.*") ? null : trimmed;
    }

    private static Map<String, String> names(JSONObject labels) {
        Map<String, String> valid = new LinkedHashMap<>();
        if (labels == null) return valid;
        java.util.Iterator<String> keys = labels.keys();
        for (int i = 0; i < LIMIT && keys.hasNext(); i++) {
            String slot = keys.next(), name = cleanName(labels.optString(slot));
            if (editable(slot) && name != null && !name.isEmpty()) valid.put(slot, name);
        }
        return valid;
    }
}
