package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Manual episode actions are separate from playback scrobbles. */
final class EpisodeWatched {
    interface Roster { List<Integer> load(int season) throws Exception; }
    private final Activity activity;
    private final String imdb, viewer, storeKey;
    private final int tmdb;
    private final AccountState owner;
    private final SharedPreferences prefs;
    private final Roster roster;
    private final Runnable changed;
    private final Map<Integer, TextView> badges = new LinkedHashMap<>();
    private final Map<Integer,Set<Integer>> cloudSeasons = new LinkedHashMap<>();
    private final Set<Integer> loading = new HashSet<>();
    private final Set<Integer> failed = new HashSet<>();
    private boolean busy;

    EpisodeWatched(Activity activity, String imdb, int tmdb, Roster roster) {
        this(activity, imdb, tmdb, roster, null);
    }

    EpisodeWatched(Activity activity, String imdb, int tmdb, Roster roster, Runnable changed) {
        this.activity = activity; this.imdb = imdb; this.tmdb = tmdb; this.roster = roster; this.changed = changed;
        owner = NoiroAccount.current(); viewer = StudioContinue.viewer(activity, owner);
        prefs = activity.getSharedPreferences("episode-marks", Context.MODE_PRIVATE);
        String series = imdb != null && imdb.matches("tt[0-9]{5,12}") ? imdb : "tmdb-" + tmdb;
        storeKey = owner.uid + "/" + viewer + "/" + series;
    }

    private boolean current() {
        AccountState now = NoiroAccount.current();
        return !activity.isFinishing() && !activity.isDestroyed()
                && (owner.signedIn() ? now.owns(owner.authKey, owner.uid) : !now.signedIn())
                && viewer.equals(StudioContinue.viewer(activity, now));
    }

    private boolean watched(int key) {
        if (UpNext.episodeWatched(activity, owner, videoId(key))) return true;
        Set<String> marks = prefs.getStringSet(storeKey, Collections.emptySet());
        if (marks.contains("-" + key)) return false;
        Set<Integer> remote = cloudSeasons.get(key / 10000);
        return (remote != null && remote.contains(key % 10000)) || marks.contains(String.valueOf(key))
                || (!owner.signedIn() && tmdb > 0 && Tmdb.episodeSeen(activity, tmdb, key / 10000, key % 10000));
    }

    private String videoId(int key) {
        return imdb + ":" + key / 10000 + ":" + key % 10000;
    }

    private boolean save(List<Integer> keys, boolean on) {
        synchronized (EpisodeWatched.class) {
            if (!current()) return false;
            Set<String> marks = new HashSet<>(prefs.getStringSet(storeKey, Collections.emptySet()));
            for (int key : keys) {
                marks.remove((on ? "-" : "") + key);
                marks.add((on ? "" : "-") + key);
            }
            return prefs.edit().putStringSet(storeKey, marks).commit();
        }
    }

    void rememberRating(int season, int number) {
        if (save(Collections.singletonList(EpisodeRange.key(season, number)), true))
            activity.runOnUiThread(() -> { if (current()) refresh(); });
    }

    private JSONObject seriesRequest() throws Exception {
        JSONObject request = new JSONObject();
        if (tmdb > 0) request.put("tmdb", tmdb);
        if (imdb != null && imdb.matches("tt[0-9]{5,12}")) request.put("imdb", imdb);
        return request;
    }

    private void loadWatchedSeason(int season) {
        if (!NoiroAccount.ready() || !current() || cloudSeasons.containsKey(season)
                || failed.contains(season) || !loading.add(season)) return;
        new Thread(() -> {
            Set<Integer> numbers = new HashSet<>();
            try {
                JSONObject request = seriesRequest().put("mode", "season").put("viewer", viewer).put("season", season);
                JSONObject result = NoiroAccount.markEpisodes(owner, request);
                if (result.getInt("season") != season) throw new IllegalStateException();
                JSONArray watched = result.getJSONArray("watched");
                for (int i = 0; i < watched.length(); i++) {
                    int number = watched.getInt(i);
                    if (number < 1 || number > 9999) throw new IllegalStateException();
                    numbers.add(number);
                }
            } catch (Exception e) {
                String reason = e instanceof AccountHttp.Failure ? ((AccountHttp.Failure)e).code : "invalid_response";
                android.util.Log.w("NoiroEpisodeMark", "season read failed: " + reason);
                activity.runOnUiThread(() -> { loading.remove(season); failed.add(season); });
                return;
            }
            activity.runOnUiThread(() -> {
                loading.remove(season);
                if (!current()) return;
                cloudSeasons.put(season, numbers);
                android.util.Log.i("NoiroEpisodeMark", "season loaded: " + numbers.size() + " watched");
                refresh();
            });
        }, "noiro-season-watched").start();
    }

    void resume() {
        failed.clear();
        cloudSeasons.clear();
        Set<Integer> visible = new HashSet<>();
        for (int key : badges.keySet()) visible.add(key / 10000);
        for (int season : visible) loadWatchedSeason(season);
        refresh();
    }

    void clearTiles() { badges.clear(); }
    void refresh() {
        for (Map.Entry<Integer, TextView> entry : badges.entrySet()) {
            TextView badge = entry.getValue();
            boolean seen = watched(entry.getKey());
            badge.setVisibility(seen ? View.VISIBLE : View.GONE);
            ((View)badge.getParent()).setContentDescription(badge.getTag() + (seen ? " · " + Ui.tr("Assistido", "Watched") : ""));
        }
    }

    void bind(FrameLayout tile, int season, int number, String title, String info, Runnable rate) {
        int key = EpisodeRange.key(season, number);
        loadWatchedSeason(season);
        float scale = TvUi.k(activity);
        TextView badge = TvUi.text(activity, scale, 24, Ui.semibold, TvUi.INK);
        badge.setTag(title); badge.setText("✓"); badge.setGravity(Gravity.CENTER);
        badge.setBackground(TvUi.round(0xD9101216, 22 * scale));
        badge.setElevation(4 * scale);
        int size = Math.round(44 * scale);
        FrameLayout.LayoutParams pos = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
        pos.topMargin = pos.rightMargin = Math.round(10 * scale);
        tile.addView(badge, pos); badges.put(key,badge);
        badge.setVisibility(watched(key) ? View.VISIBLE : View.GONE);
        if (watched(key)) tile.setContentDescription(title + " · " + Ui.tr("Assistido", "Watched"));
        tile.setOnLongClickListener(v -> {
            if (!current()) return true;
            List<String> labels = new ArrayList<>();
            List<Runnable> actions = new ArrayList<>();
            addWatchActions(season, number, labels, actions);
            if (info != null && !info.isEmpty()) {
                labels.add(Ui.tr("Informações do episódio", "Episode information"));
                actions.add(() -> new AlertDialog.Builder(activity,R.style.Noiro_MenuDialog).setTitle(title)
                        .setMessage(info).setPositiveButton(android.R.string.ok,null).show());
            }
            if (rate != null) {labels.add(Ui.tr("Avaliar episódio", "Rate episode")); actions.add(rate);}
            TvUi.popover(activity, tile, MediaMenu.anchor(tile), title, labels.toArray(new String[0]),
                    index -> { if (current()) actions.get(index).run(); }, false, true);
            return true;
        });
    }

    void addWatchActions(int season, int number, List<String> labels, List<Runnable> actions) {
        int key = EpisodeRange.key(season, number);
        boolean seen = watched(key);
        labels.add(seen ? Ui.tr("Marcar como não assistido", "Mark as unwatched")
                : Ui.tr("Marcar como assistido", "Mark as watched"));
        actions.add(() -> mark(key, false, !seen));
        if (number > 1) {
            labels.add(seen ? Ui.tr("Marcar até aqui como não assistido", "Mark to here as unwatched")
                    : Ui.tr("Marcar até aqui como assistido", "Mark to here as watched"));
            actions.add(() -> mark(key, true, !seen));
        }
    }

    static void confirmInWeTrakr(AccountState owner, JSONObject series, List<Integer> keys) throws Exception {
        JSONArray pairs = new JSONArray();
        for (int key : keys) pairs.put(new JSONArray().put(key / 10000).put(key % 10000));
        JSONObject reply = NoiroAccount.markEpisodes(owner, series.put("episodes", pairs));
        if (reply.optInt("confirmed") != keys.size()) throw new AccountHttp.Failure("wetrakr_unconfirmed");
    }

    private void mark(int target, boolean through, boolean on) {
        if (busy || !current()) return;
        busy = true;
        Toast.makeText(activity, Ui.tr("Salvando…", "Saving…"), Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            int saved = 0, confirmed = 0;
            String message;
            String stage = "episode_list";
            try {
                List<Integer> keys = through ? EpisodeRange.through(roster.load(target / 10000), target)
                        : Collections.singletonList(target);
                stage = "tv_storage";
                if (!save(keys, on)) throw new IllegalStateException();
                List<String> videos = Collections.emptyList();
                if (changed != null || !on) {
                    videos = new ArrayList<>(keys.size());
                    for (int key : keys) videos.add(videoId(key));
                    if (!UpNext.updateEpisodeWatchMarks(activity, owner, viewer, videos, on)) {
                        throw new IllegalStateException();
                    }
                }
                saved = keys.size();
                if (changed != null) activity.runOnUiThread(() -> { if (current()) changed.run(); });
                // WeTrakr writes update the owner's history. Named viewers keep their own local marks.
                boolean eligible = on && owner.signedIn() && "main".equals(viewer);
                boolean direct = changed != null && eligible && !WeTrakrSync.clientId(activity, owner).isEmpty();
                boolean cloud = eligible && !direct && NoiroAccount.ready();
                if (cloud) {
                    stage = "wetrakr";
                    for (int start = 0; start < keys.size(); start += 100) {
                        if (!current()) throw new AccountHttp.Failure("identity_mismatch");
                        List<Integer> batch = keys.subList(start, Math.min(start + 100, keys.size()));
                        confirmInWeTrakr(owner, seriesRequest(), batch);
                        confirmed += batch.size();
                    }
                }
                if (direct) {
                    stage = "wetrakr";
                    message = queueWatchMarks(videos);
                } else {
                    message = (on ? Ui.tr("Episódios marcados", "Episodes marked watched")
                            : Ui.tr("Episódios marcados como não assistidos", "Episodes marked unwatched")) + ": " + saved
                            + (cloud ? " · WeTrakr" : Ui.tr(" · nesta TV", " · on this TV"));
                }
            } catch (Exception failure) {
                String code = failure instanceof AccountHttp.Failure ? ((AccountHttp.Failure)failure).code : stage;
                android.util.Log.w("NoiroEpisodeMark", "stage=" + stage + " code=" + code + " confirmed=" + confirmed);
                switch (code) {
                    case "wetrakr_connect_required":
                        message = Ui.tr("Reconecte o WeTrakr em Noiro.tv.", "Reconnect WeTrakr on Noiro.tv."); break;
                    case "wetrakr_episode_not_found":
                        message = Ui.tr("Episódio não encontrado no WeTrakr.", "WeTrakr couldn't find the requested episode(s)."); break;
                    case "wetrakr_write_forbidden":
                        message = Ui.tr("O WeTrakr recusou a alteração.", "WeTrakr denied permission to change watch history."); break;
                    case "wetrakr_unconfirmed":
                        message = Ui.tr("O histórico do WeTrakr não confirmou a seleção.", "WeTrakr history didn't confirm the full selection."); break;
                    case "wetrakr_unavailable":
                        message = Ui.tr("O WeTrakr está indisponível no momento.", "WeTrakr is temporarily unavailable."); break;
                    case "episode_list":
                        message = Ui.tr("Não foi possível carregar os episódios anteriores.", "Couldn't load the earlier episode list."); break;
                    case "tv_storage":
                        message = Ui.tr("Falha ao salvar a marca nesta TV.", "Couldn't save the watched badge on this TV."); break;
                    case "rate_limited":
                        message = Ui.tr("Limite de pedidos. Tente mais tarde.", "Too many requests. Try again shortly."); break;
                    default:
                        message = Ui.tr("Não foi possível sincronizar com o WeTrakr.", "Couldn't sync with WeTrakr."); break;
                }
                if (saved > 0) message = Ui.tr("Salvo nesta TV. ", "Saved on this TV. ") + message;
                if (confirmed > 0) message += " (" + confirmed + Ui.tr(" confirmados)", " confirmed)");
            }
            final String status = message;
            activity.runOnUiThread(() -> {
                busy = false;
                if (!current()) return;
                refresh(); Toast.makeText(activity, status, Toast.LENGTH_LONG).show();
            });
        }, "noiro-mark-episodes").start();
    }

    private String queueWatchMarks(List<String> videos) throws AccountHttp.Failure {
        int result = R.string.episode_watch_sync_queued;
        for (String video : videos) {
            if (!current()) throw new AccountHttp.Failure("identity_mismatch");
            WeTrakrSync.EnqueueResult queued = WeTrakrSync.enqueueEpisode(activity, owner, video, true);
            if (queued == WeTrakrSync.EnqueueResult.QUEUE_FAILED) {
                result = R.string.episode_watch_sync_queue_failed;
            } else if (queued == WeTrakrSync.EnqueueResult.NOT_CONNECTED && result == R.string.episode_watch_sync_queued) {
                result = R.string.episode_watch_sync_disconnected;
            }
        }
        return Ui.string(activity, result);
    }
}
