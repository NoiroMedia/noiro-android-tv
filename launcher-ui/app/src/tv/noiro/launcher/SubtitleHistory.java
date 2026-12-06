package tv.noiro.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/** Keeps the most recent completed choices on this device. Stored identities are hashes. */
final class SubtitleHistory {
    private static final int LIMIT = 100;
    final String exact, provider, language;

    private SubtitleHistory(String exact, String provider, String language) {
        this.exact = exact;
        this.provider = provider;
        this.language = language;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("subtitle-history", Context.MODE_PRIVATE);
    }

    private static String exactKey(AccountState owner, String videoId, StremioStreams.Source source, SubtitleRelease release) {
        if (source.videoHash.matches("[a-fA-F0-9]{16}"))
            return PlayerSegmentStore.key(owner, videoId + "\n" + source.videoHash.toLowerCase(java.util.Locale.ROOT));
        if (release.name.isEmpty() && release.family().isEmpty() && !source.videoSize.matches("[0-9]{1,18}")) return "";
        return PlayerSegmentStore.key(owner, videoId + "\n" + source.addon + "\n" + release.name
                + "\n" + release.family() + "\n" + source.videoSize);
    }

    private static String seriesKey(AccountState owner, String videoId, SubtitleRelease release) {
        int separator = videoId.indexOf(':');
        if (separator < 0 || release.family().isEmpty()) return "";
        return PlayerSegmentStore.key(owner, videoId.substring(0, separator) + "\n" + release.family());
    }

    private static String provider(AccountState owner, AddonSubtitles.Option option) {
        return option.provider.isEmpty() ? "" : PlayerSegmentStore.key(owner, option.provider);
    }

    private static String optionId(AccountState owner, AddonSubtitles.Option option) {
        return option.id.isEmpty() || option.provider.isEmpty() ? "" : PlayerSegmentStore.key(owner,
                option.provider + "\n" + option.id + "\n" + option.language);
    }

    private static JSONArray entries(Context context, AccountState owner) {
        try { return new JSONArray(prefs(context).getString(PlayerSegmentStore.key(owner, "subtitle-history"), "[]")); }
        catch (org.json.JSONException invalid) { return new JSONArray(); }
    }

    static SubtitleHistory load(Context context, AccountState owner, String videoId, StremioStreams.Source source,
                                SubtitleRelease release) {
        String video = exactKey(owner, videoId, source, release), series = seriesKey(owner, videoId, release);
        JSONArray values = entries(context, owner);
        JSONObject similar = null;
        for (int i = 0; i < Math.min(LIMIT, values.length()); i++) {
            JSONObject entry = values.optJSONObject(i);
            if (entry == null) continue;
            if (!video.isEmpty() && video.equals(entry.optString("video")))
                return new SubtitleHistory(entry.optString("option"), entry.optString("provider"), entry.optString("language"));
            if (similar == null && !series.isEmpty() && series.equals(entry.optString("series"))) similar = entry;
        }
        return similar == null ? new SubtitleHistory("", "", "")
                : new SubtitleHistory("", similar.optString("provider"), similar.optString("language"));
    }

    boolean exact(AccountState owner, AddonSubtitles.Option option) {
        return !exact.isEmpty() && exact.equals(optionId(owner, option));
    }

    boolean preferredProvider(AccountState owner, AddonSubtitles.Option option) {
        return !provider.isEmpty() && provider.equals(provider(owner, option));
    }

    static synchronized void save(Context context, AccountState owner, String videoId, StremioStreams.Source source,
                                  SubtitleRelease release, AddonSubtitles.Option option, String displayLanguage) {
        if (!NoiroAccount.current().owns(owner.authKey, owner.uid)) return;
        String language = SubtitleSelection.normalize(displayLanguage);
        String video = exactKey(owner, videoId, source, release), series = seriesKey(owner, videoId, release);
        if (language.isEmpty() || video.isEmpty() && series.isEmpty() || option.provider.isEmpty()) return;
        try {
            JSONArray old = entries(context, owner), updated = new JSONArray();
            updated.put(new JSONObject().put("video", video).put("series", series)
                    .put("provider", provider(owner, option)).put("option", optionId(owner, option))
                    .put("language", language));
            for (int i = 0; i < old.length() && updated.length() < LIMIT; i++) {
                JSONObject entry = old.optJSONObject(i);
                if (entry != null && (video.isEmpty() || !video.equals(entry.optString("video")))) updated.put(entry);
            }
            prefs(context).edit().putString(PlayerSegmentStore.key(owner, "subtitle-history"), updated.toString()).apply();
        } catch (org.json.JSONException invalid) { /* Ignore an invalid local history entry. */ }
    }
}
