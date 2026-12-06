package tv.noiro.launcher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Account-bound progress from optional Noiro cloud or the standalone app's local history. */
final class UpNext {
    static final class Item {
        String type, id, videoId;
        long positionMs, durationMs, lastWatched;
        double progress;
        boolean next, studio;
        String group = "", viewer = "main";
        boolean playable() { return UpNextPolicy.valid(type, id, videoId); }
        boolean isEpisode() { return "series".equals(type) && playable(); }
        String action() { return !playable() ? "Details" : next ? "Play " + UpNextPolicy.episode(videoId) : "Resume"; }
        String detail() {
            String episode = UpNextPolicy.episode(videoId);
            if (!playable()) return "";
            String text = next ? "Next episode" : durationMs > positionMs && durationMs > 0
                    ? Math.max(1, (durationMs - positionMs + 59999) / 60000) + " min left"
                    : Math.round(progress) + "% watched";
            return episode.isEmpty() ? text : episode + " · " + text;
        }
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService artworkIo = Executors.newFixedThreadPool(2);
    private final Runnable changed;
    private final Context context;
    private static final String HIDDEN_PREFS = "up-next-local-hidden";
    private static final String WATCHED_EPISODES_PREFS = "up-next-local-watched-episodes";
    private static final Object HIDDEN_LOCK = new Object();
    // Local-only dismissal; never writes watched state back to Stremio or Noiro.tv.
    private static String hiddenKey(AccountState owner, String viewer) {
        return "uid:" + owner.uid + ("main".equals(viewer) ? "" : ":viewer:" + viewer);
    }
    static boolean isHidden(Context context, AccountState owner, Item item) {
        if (item == null || owner.uid.isEmpty()) return false;
        Set<String> values = context.getSharedPreferences(HIDDEN_PREFS, Context.MODE_PRIVATE)
                .getStringSet(hiddenKey(owner, item.viewer), java.util.Collections.emptySet());
        return UpNextLocalPolicy.isHidden(values, item.type, item.id);
    }
    static boolean setHidden(Context context, AccountState owner, Item item, int tmdbId, boolean hidden) {
        if (item == null || !NoiroAccount.current().owns(owner.authKey, owner.uid)
                || !item.viewer.equals(StudioContinue.viewer(context, owner))) return false;
        synchronized (HIDDEN_LOCK) {
            android.content.SharedPreferences prefs = context.getSharedPreferences(HIDDEN_PREFS, Context.MODE_PRIVATE);
            String key = hiddenKey(owner, item.viewer);
            Set<String> values = UpNextLocalPolicy.setHidden(
                    prefs.getStringSet(key, java.util.Collections.emptySet()), item.type, item.id, tmdbId, hidden);
            return prefs.edit().putStringSet(key, values).commit();
        }
    }
    static void clearHiddenForTitle(Context context, AccountState owner, String kind, int tmdbId) {
        if (tmdbId <= 0 || owner.uid.isEmpty() || !NoiroAccount.current().owns(owner.authKey, owner.uid)) return;
        synchronized (HIDDEN_LOCK) {
            android.content.SharedPreferences prefs = context.getSharedPreferences(HIDDEN_PREFS, Context.MODE_PRIVATE);
            String key = hiddenKey(owner, StudioContinue.viewer(context, owner));
            Set<String> original = prefs.getStringSet(key, java.util.Collections.emptySet());
            Set<String> values = UpNextLocalPolicy.clearTitle(original, kind, tmdbId);
            if (!values.equals(original)) prefs.edit().putStringSet(key, values).apply();
        }
    }
    private static Set<String> watchedEpisodes(Context context, AccountState owner) {
        if (!NoiroAccount.current().owns(owner.authKey, owner.uid)) return Collections.emptySet();
        return context.getSharedPreferences(WATCHED_EPISODES_PREFS, Context.MODE_PRIVATE)
                .getStringSet(hiddenKey(owner, StudioContinue.viewer(context, owner)), Collections.emptySet());
    }
    static boolean episodeWatched(Context context, AccountState owner, String videoId) {
        return watchedEpisodes(context, owner).contains(videoId);
    }
    static synchronized boolean updateEpisodeWatchMarks(Context context, AccountState owner, String viewer,
                                                        List<String> videoIds, boolean watched) {
        AccountState now = NoiroAccount.current();
        if (!watched && !owner.signedIn() && !now.signedIn()) return true;
        if (!now.owns(owner.authKey, owner.uid) || !viewer.equals(StudioContinue.viewer(context, now))) return false;
        if (watched) {
            for (String videoId : videoIds) {
                int separator = videoId == null ? -1 : videoId.indexOf(':');
                if (separator < 0 || !UpNextPolicy.valid("series", videoId.substring(0, separator), videoId)) return false;
            }
        }
        android.content.SharedPreferences prefs = context.getSharedPreferences(WATCHED_EPISODES_PREFS, Context.MODE_PRIVATE);
        String key = hiddenKey(owner, viewer);
        Set<String> values = new HashSet<>(prefs.getStringSet(key, Collections.emptySet()));
        if (!(watched ? values.addAll(videoIds) : values.removeAll(videoIds))) return true;
        // Manual episode state is stored separately from the playback progress outbox.
        return prefs.edit().putStringSet(key, values).commit();
    }
    private List<Recs.Pick> items = new ArrayList<>();
    private AccountState owner = AccountState.EMPTY;
    private final java.util.Map<String, JSONObject> artwork = new java.util.HashMap<>();
    private final java.util.Set<String> artworkPending = new java.util.HashSet<>();
    private final java.util.Map<String, Long> artworkFailed = new java.util.HashMap<>();
    private JSONArray localEvents = new JSONArray();
    private List<Recs.Pick> cloudItems = new ArrayList<>();
    private final java.util.Map<String, List<PlayerSessionPolicy.Episode>> localEpisodes = new java.util.HashMap<>();
    private final java.util.Map<String, Long> localEpisodesUntil = new java.util.HashMap<>();
    private final java.util.Set<String> localEpisodesPending = new java.util.HashSet<>();
    private boolean busy, active, destroyed, cloud, showLocal, cloudPartial, refreshAfterCurrent;
    private boolean cloudContinueEnabled = true;
    private String viewer = "main";
    boolean loaded;
    private int generation, scopeGeneration;
    private String message = "Loading Up Next…";
    UpNext(Context context, Runnable changed) { WatchProgress.init(context); this.context = context.getApplicationContext(); this.changed = changed; }
    List<Recs.Pick> items() {
        List<Recs.Pick> visible = new ArrayList<>();
        if (!scopeCurrent()) return visible;
        Set<String> watched = watchedEpisodes(context, owner);
        long now = System.currentTimeMillis();
        for (Recs.Pick pick : items) {
            if (isHidden(context, owner, pick.continuing)) continue;
            if ("main".equals(pick.continuing.viewer) && !pick.continuing.studio
                    && pick.id > 0 && Tmdb.isSeen(context, pick.kind, pick.id)) continue;
            Recs.Pick projected = afterWatchedEpisodes(pick, watched, now);
            if (projected != null) visible.add(projected);
        }
        return visible;
    }
    private Recs.Pick afterWatchedEpisodes(Recs.Pick pick, Set<String> watched, long now) {
        Item current = pick.continuing;
        if (!current.isEpisode() || !watched.contains(current.videoId)) return pick;
        List<PlayerSessionPolicy.Episode> roster = localEpisodes.get(current.id);
        if (roster == null) return null;
        String video = current.videoId;
        do {
            PlayerSessionPolicy.Episode successor = PlayerSessionPolicy.adjacent(roster, video, 1, now);
            if (successor == null) return null;
            video = successor.id;
        } while (watched.contains(video));
        Item next = new Item();
        next.type = current.type;
        next.id = current.id;
        next.videoId = video;
        next.next = true;
        next.studio = current.studio;
        next.group = current.group;
        next.viewer = current.viewer;
        next.lastWatched = current.lastWatched;
        Recs.Pick projected = new Recs.Pick();
        projected.continuing = next;
        projected.id = pick.id;
        projected.kind = pick.kind;
        projected.imdb = pick.imdb;
        projected.title = pick.title;
        projected.meta = next.detail();
        projected.logo = pick.logo;
        projected.poster = pick.poster;
        projected.backdrop = pick.backdrop;
        projected.hero = pick.hero;
        projected.rating = pick.rating;
        projected.ratingCount = pick.ratingCount;
        return projected;
    }
    void localWatchChanged() {
        if (active && !destroyed && scopeCurrent()) loadEpisodeRosters(owner);
        changed.run();
    }
    String message() { return message; }
    private boolean scopeCurrent() {
        return NoiroAccount.current().owns(owner.authKey, owner.uid) && cloud == NoiroAccount.ready()
                && viewer.equals(StudioContinue.viewer(context, owner));
    }
    boolean loading() { return !scopeCurrent() || !loaded || !localEpisodesPending.isEmpty(); }
    private void applyArtwork(Recs.Pick pick, JSONObject media) {
        pick.hero = StudioHome.heroMetadata(pick.hero, media);
        if (media.optString("id").startsWith("tt")) {
            pick.imdb = pick.continuing.id;
            if (pick.poster == null || pick.poster.isEmpty()) pick.poster = media.optString("poster");
            if (pick.backdrop == null || pick.backdrop.isEmpty()) pick.backdrop = media.optString("background");
            if (pick.logo.isEmpty()) pick.logo = media.optString("logo");
            return;
        }
        pick.id = media.optInt("id");
        if (!pick.continuing.studio || pick.poster.isEmpty()) pick.poster = media.optString("poster_path", "");
        if (!pick.continuing.studio || pick.backdrop.isEmpty()) pick.backdrop = media.optString("backdrop_path", "");
        pick.rating = media.optDouble("vote_average", 0); pick.ratingCount = media.optInt("vote_count");
    }
    // Fetch only visible cards. Continue pointers become playable before artwork
    // lookup, and a slow metadata service cannot block the entire personal feed.
    void enrich(Recs.Pick pick) {
        if (pick.continuing == null || destroyed || !active) return;
        String key = pick.kind + ":" + pick.continuing.id;
        JSONObject hit = artwork.get(key);
        if (hit != null) { applyArtwork(pick, hit); return; }
        if (artworkPending.contains(key) || System.currentTimeMillis() < artworkFailed.getOrDefault(key, 0L)) return;
        artworkPending.add(key); AccountState expected = owner; int scope = scopeGeneration;
        artworkIo.execute(() -> {
            JSONObject result = titleMetadata(pick, expected);
            main.post(() -> {
                if (destroyed || scope != scopeGeneration || !NoiroAccount.current().owns(expected.authKey, expected.uid)) return;
                artworkPending.remove(key);
                if (result == null) { artworkFailed.put(key, System.currentTimeMillis() + 60_000); return; }
                artwork.put(key, result);
                for (Recs.Pick item : items) if ((item.kind + ":" + item.continuing.id).equals(key)) applyArtwork(item, result);
                changed.run();
            });
        });
    }

    private JSONObject titleMetadata(Recs.Pick pick, AccountState expected) {
        boolean series = "tv".equals(pick.kind);
        String imdb = pick.continuing.id;
        if (!localMode(expected)) {
            try {
                JSONObject find = Tmdb.get("/find/" + imdb + "?external_source=imdb_id");
                JSONArray matches = find.optJSONArray(series ? "tv_results" : "movie_results");
                JSONObject match = matches == null ? null : matches.optJSONObject(0);
                if (match != null) return match;
            } catch (Exception unavailable) { /* The public lookup can still resolve this title. */ }
        }
        try { return FreeCatalog.metadata(series ? "series" : "movie", imdb); }
        catch (Exception unavailable) { return null; }
    }
    void resume() {
        active = true;
        refreshAfterCurrent = busy;
        refresh();
    }
    void selectionChanged() {
        if (active && !scopeCurrent()) refresh();
    }
    void pause() { active = false; main.removeCallbacks(poll); }
    void destroy() { destroyed = true; generation++; pause(); io.shutdownNow(); artworkIo.shutdownNow(); }
    private final Runnable poll = () -> { if (active) refresh(); };
    private void schedule() {
        main.removeCallbacks(poll);
        if (!active) return;
        if (refreshAfterCurrent && !busy) {
            refreshAfterCurrent = false;
            main.post(poll);
        } else main.postDelayed(poll, 30_000);
    }
    private boolean localMode(AccountState expected) {
        return AppIdentity.standalone(context) && expected.signedIn() && !NoiroAccount.ready();
    }
    static List<Recs.Pick> picks(JSONArray values, boolean studio, String viewer, String group) {
        List<Recs.Pick> out = new ArrayList<>();
        for (int i = 0; values != null && i < Math.min(500, values.length()); i++) {
            JSONObject v = values.optJSONObject(i); if (v == null) continue;
            Item item = new Item(); item.type = v.optString("type"); item.id = v.optString("id"); item.videoId = v.optString("videoId", item.id);
            item.studio = studio; item.viewer = viewer; item.group = group;
            if (studio && item.videoId.isEmpty() && "movie".equals(item.type)) item.videoId = item.id;
            boolean showDetails = studio && "series".equals(item.type) && item.id.matches("tt[0-9]{5,12}")
                    && (item.videoId.isEmpty() || item.videoId.equals(item.id));
            if (!item.playable() && !showDetails) continue;
            item.next = v.optBoolean("upNext"); item.progress = Math.max(0, Math.min(100, v.optDouble("resumePercent", v.optDouble("progress", 0))));
            item.positionMs = Math.max(0, v.optLong("positionMs")); item.durationMs = Math.max(0, v.optLong("durationMs"));
            item.lastWatched = StudioContinue.timestamp(v.optString("lastWatched"));
            if (item.lastWatched <= 0) item.lastWatched = Math.max(0, v.optLong("eventAt"));
            Recs.Pick p = new Recs.Pick(); p.kind = "series".equals(item.type) ? "tv" : "movie";
            p.imdb = item.id; p.title = v.optString("name", item.id); p.continuing = item; p.meta = item.detail();
            p.hero = StudioHome.heroMetadata(v);
            if (studio) StudioContinue.artwork(p, v);
            out.add(p);
        }
        return out;
    }
    private void publishLocal(AccountState expected) {
        if (destroyed || !showLocal || !NoiroAccount.current().owns(expected.authKey, expected.uid)
                || !viewer.equals(StudioContinue.viewer(context, expected))) return;
        items = picks(LocalContinue.project(localEvents, localEpisodes, System.currentTimeMillis()),
                false, viewer, cloud ? "This TV" : "");
        if (cloud && "main".equals(viewer)) {
            java.util.Map<String, Recs.Pick> localByTitle = new java.util.LinkedHashMap<>();
            for (Recs.Pick pick : items) localByTitle.put(pick.kind + ":" + pick.continuing.id, pick);
            items = new ArrayList<>();
            for (Recs.Pick remote : cloudItems) {
                Recs.Pick local = localByTitle.remove(remote.kind + ":" + remote.continuing.id);
                boolean newer = local != null && remote.continuing.group.isEmpty() && remote.continuing.lastWatched > 0
                        && local.continuing.lastWatched > remote.continuing.lastWatched;
                if (newer) local.hero = StudioHome.heroMetadata(local.hero, remote.hero);
                items.add(newer ? local : remote);
            }
            items.addAll(localByTitle.values());
        } else {
            Set<String> localMedia = new java.util.HashSet<>();
            for (Recs.Pick pick : items) localMedia.add(pick.kind + ":" + pick.continuing.id);
            for (Recs.Pick pick : cloudItems) {
                if (!pick.continuing.group.isEmpty() || !localMedia.contains(pick.kind + ":" + pick.continuing.id))
                    items.add(pick);
            }
        }
        for (Recs.Pick pick : items) {
            JSONObject hit = artwork.get(pick.kind + ":" + pick.continuing.id);
            if (hit != null) applyArtwork(pick, hit);
        }
        loaded = true;
        message = feedMessage(items, cloudPartial);
        loadEpisodeRosters(expected);
        changed.run();
    }
    private static String feedMessage(List<Recs.Pick> items, boolean partial) {
        if (!items.isEmpty()) return "";
        return partial ? "Couldn't refresh all progress. Try again shortly."
                : "Nothing to continue yet. Start watching a movie or show.";
    }
    private void loadEpisodeRosters(AccountState expected) {
        Set<String> needed = new LinkedHashSet<>();
        Set<String> watched = watchedEpisodes(context, expected);
        for (Recs.Pick pick : items) {
            Item item = pick.continuing;
            if (item.isEpisode() && watched.contains(item.videoId)) needed.add(item.id);
        }
        if (showLocal) needed.addAll(LocalContinue.completedSeries(localEvents));
        localEpisodes.keySet().retainAll(needed);
        localEpisodesUntil.keySet().retainAll(needed);
        long now = System.currentTimeMillis(); int requests = 0;
        for (String imdb : needed) {
            if (requests >= 8) break;
            if (localEpisodesPending.contains(imdb) || now < localEpisodesUntil.getOrDefault(imdb, 0L)) continue;
            requests++; localEpisodesPending.add(imdb); int scope = scopeGeneration;
            artworkIo.execute(() -> {
                JSONObject media = null; List<PlayerSessionPolicy.Episode> roster = null;
                try {
                    media = FreeCatalog.metadata("series", imdb);
                    roster = PlayerEpisodes.fromMetadata(imdb, media);
                } catch (Exception unavailable) { /* Preserve the completed anchor and retry metadata later. */ }
                final JSONObject metadata = media; final List<PlayerSessionPolicy.Episode> result = roster;
                main.post(() -> {
                    if (destroyed || scope != scopeGeneration || !NoiroAccount.current().owns(expected.authKey, expected.uid)) return;
                    localEpisodesPending.remove(imdb);
                    localEpisodesUntil.put(imdb, System.currentTimeMillis() + (result == null ? 60_000 : 30 * 60_000));
                    if (result != null) {
                        localEpisodes.put(imdb, result);
                        if (showLocal) artwork.put("tv:" + imdb, metadata);
                    }
                    if (showLocal) publishLocal(expected);
                    else changed.run();
                });
            });
        }
    }
    private void refreshLocal(AccountState expected, int run) {
        io.execute(() -> {
            JSONArray saved = WatchProgress.local(expected);
            main.post(() -> {
                if (destroyed || run != generation) return;
                busy = false;
                if (NoiroAccount.current().owns(expected.authKey, expected.uid) && localMode(expected)) {
                    java.util.Set<String> keys = LocalContinue.mediaKeys(saved);
                    artwork.keySet().retainAll(keys); artworkFailed.keySet().retainAll(keys);
                    showLocal = true;
                    localEvents = saved;
                    publishLocal(expected);
                }
                schedule();
            });
        });
    }
    private void refresh() {
        AccountState expected = NoiroAccount.current();
        boolean ready = NoiroAccount.ready();
        String selected = ready ? StudioContinue.viewer(context, expected) : "main";
        if (!expected.owns(owner.authKey, owner.uid) || !viewer.equals(selected) || ready != cloud) {
            generation++; scopeGeneration++; busy = false; refreshAfterCurrent = false; viewer = selected; cloud = ready;
            owner = expected; items.clear(); artwork.clear(); artworkFailed.clear(); artworkPending.clear();
            showLocal = false; cloudPartial = false; cloudContinueEnabled = true; cloudItems = new ArrayList<>();
            localEvents = new JSONArray(); localEpisodes.clear(); localEpisodesUntil.clear(); localEpisodesPending.clear();
            loaded = false; message = "Loading Up Next…"; changed.run();
        }
        if (busy || destroyed || !NoiroAccount.ready() && !localMode(expected)) { schedule(); return; }
        busy = true; final int run = ++generation;
        if (localMode(expected)) { refreshLocal(expected, run); return; }
        io.execute(() -> {
            StudioContinue.Result read;
            try {
                // The Main outbox is retried independently of reads and only while displaying Main.
                if ("main".equals(selected)) {
                    try { WatchProgress.flush(expected); } catch (Exception pending) { /* Retry next refresh. */ }
                }
                read = StudioContinue.read(expected, selected);
            } catch (Exception unavailable) {
                read = null;
            }
            final StudioContinue.Result feed = read;
            boolean fallback = AppIdentity.standalone(context) && (feed == null || feed.enabled && feed.unavailable);
            JSONArray saved = fallback || feed != null && feed.local
                    ? WatchProgress.local(expected, selected) : new JSONArray();
            main.post(() -> {
                if (destroyed || run != generation) return;
                busy = false;
                if (!NoiroAccount.current().owns(expected.authKey, expected.uid)
                        || !NoiroAccount.ready() || !selected.equals(StudioContinue.viewer(context, expected))) {
                    if (active) refresh();
                    return;
                }
                if (feed != null) {
                    cloudContinueEnabled = feed.enabled;
                    cloudItems = feed.items;
                }
                loaded = true;
                cloudPartial = feed == null || feed.unavailable;
                showLocal = cloudContinueEnabled && (fallback || feed != null && feed.local);
                localEvents = saved;
                if (showLocal) {
                    publishLocal(expected);
                } else {
                    items = cloudItems;
                    loadEpisodeRosters(expected);
                    message = feedMessage(items, cloudPartial);
                    changed.run();
                }
                schedule();
            });
        });
    }
}
