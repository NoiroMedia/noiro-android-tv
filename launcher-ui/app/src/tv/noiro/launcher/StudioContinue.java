package tv.noiro.launcher;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Read the published Home's Continue Watching policy using the current device session. */
final class StudioContinue {
    static final class Result {
        final List<Recs.Pick> items = new ArrayList<>();
        boolean enabled = true;
        boolean unavailable, local;
    }

    static String viewer(Context context, AccountState owner) {
        return NoiroAccount.ready() ? StudioHome.selection(context, owner) : "main";
    }

    static Result read(AccountState owner, String viewer) throws Exception {
        JSONObject home = StudioHome.continuePage(owner, viewer, "");
        Result result = new Result();
        if (Boolean.FALSE.equals(home.opt("active"))) {
            // Older accounts without a published Home retain their Main history.
            if ("main".equals(viewer)) {
                JSONObject progress = NoiroAccount.progress(null, owner);
                result.items.addAll(UpNext.picks(progress.optJSONArray("items"), false, viewer, ""));
                JSONArray sources = progress.optJSONArray("sources");
                for (int i = 0; sources != null && i < sources.length(); i++) {
                    result.unavailable |= ViewingSync.sourceUnavailable(sources.optJSONObject(i));
                }
            } else result.local = true;
            return result;
        }
        JSONObject policy = home.getJSONObject("continueWatching");
        if (!policy.optBoolean("enabled")) {
            result.enabled = false;
            return result;
        }
        result.local = !"main".equals(viewer);
        boolean separate = "separate".equals(policy.optString("mode"));
        JSONArray sources = policy.getJSONArray("sources");
        for (int i = 0; i < sources.length(); i++) {
            String source = sources.optString(i);
            if (!source.equals("kodi") && !policy.optBoolean("accountHistory")) continue;
            String label = label(source);
            if (label.isEmpty()) continue;
            try {
                JSONObject page = StudioHome.continuePage(owner, viewer, source);
                if (!source.equals(page.optString("source")) || page.optBoolean("failed")
                        || home.optLong("revision") != page.optLong("revision")) {
                    result.unavailable = true;
                    continue;
                }
                result.items.addAll(UpNext.picks(page.getJSONArray("items"), true, viewer, separate ? label : ""));
            } catch (Exception unavailable) {
                result.unavailable = true;
            }
        }
        if (!separate) {
            result.items.sort((a, b) -> Long.compare(b.continuing.lastWatched, a.continuing.lastWatched));
            Set<String> seen = new HashSet<>();
            result.items.removeIf(p -> !seen.add(p.kind + ":" + p.imdb));
        }
        return result;
    }

    private static String label(String source) {
        switch (source) {
            case "kodi": return "Kodi";
            case "stremio": return "Stremio";
            case "wetrakr": return "WeTrakr";
            case "trakt": return "Trakt";
            case "simkl": return "Simkl";
            default: return "";
        }
    }

    static long timestamp(String raw) {
        if (raw.isEmpty()) return 0;
        try {
            double value = Double.parseDouble(raw);
            return (long) (value < 100_000_000_000L ? value * 1000 : value);
        } catch (NumberFormatException ignored) {
            try { return Instant.parse(raw).toEpochMilli(); }
            catch (java.time.DateTimeException ignoredDate) {
                try { return LocalDate.parse(raw).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(); }
                catch (java.time.DateTimeException unknown) { return 0; }
            }
        }
    }

    static void artwork(Recs.Pick pick, JSONObject data) {
        pick.poster = StudioHome.art(data, "poster");
        pick.backdrop = StudioHome.art(data, "landscape");
        if (pick.backdrop.isEmpty()) pick.backdrop = StudioHome.art(data, "background");
        pick.logo = StudioHome.art(data, "logo");
    }
}
