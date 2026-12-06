package tv.noiro.launcher;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** Shared card actions; preserves the launcher's existing popover and title identity. */
final class MediaMenu {
    static boolean supported(String kind) { return "movie".equals(kind) || "tv".equals(kind); }
    static void addContinueEpisodeWatchActions(Activity activity, UpNext.Item continuing, int tmdbId,
                                               List<String> labels, List<Runnable> actions, Runnable changed) {
        if (continuing == null || !continuing.isEpisode()
                || !continuing.viewer.equals(StudioContinue.viewer(activity, NoiroAccount.current()))) return;
        String imdb = continuing.id;
        String[] parts = continuing.videoId.split(":");
        int season = Integer.parseInt(parts[1]);
        int number = Integer.parseInt(parts[2]);
        int target = EpisodeRange.key(season, number);
        EpisodeWatched marks = new EpisodeWatched(activity, imdb, tmdbId,
                selected -> continueEpisodeRoster(imdb, tmdbId, selected, target), changed);
        marks.addWatchActions(season, number, labels, actions);
    }

    private static List<Integer> continueEpisodeRoster(String imdb, int tmdbId, int season, int target) throws Exception {
        List<Integer> keys = new ArrayList<>();
        try {
            JSONArray videos = FreeCatalog.metadata("series", imdb).getJSONArray("videos");
            for (int i = 0; i < videos.length(); i++) {
                JSONObject video = videos.optJSONObject(i);
                if (video == null) continue;
                int videoSeason = video.optInt("season", -1);
                int episode = video.optInt("episode");
                if (videoSeason >= 0 && videoSeason <= 999 && episode > 0 && episode <= 9999) {
                    keys.add(EpisodeRange.key(videoSeason, episode));
                }
            }
            if (keys.contains(target) || !Tmdb.hasKey()) return keys;
        } catch (InterruptedException stopped) {
            throw stopped;
        } catch (Exception unavailable) {
            if (!Tmdb.hasKey()) throw unavailable;
        }

        if (tmdbId <= 0) {
            JSONObject match = StudioHome.tmdbMatch(imdb, "tv");
            if (match == null || match.optInt("id") <= 0) return keys;
            tmdbId = match.getInt("id");
        }
        String show = "/tv/" + tmdbId;
        keys.clear();
        addTmdbEpisodes(show, season, keys);
        if (season <= 1) return keys;
        JSONArray seasons = Tmdb.get(show).getJSONArray("seasons");
        for (int i = 0; i < seasons.length(); i++) {
            int earlier = seasons.getJSONObject(i).optInt("season_number");
            if (earlier > 0 && earlier < season) addTmdbEpisodes(show, earlier, keys);
        }
        return keys;
    }

    private static void addTmdbEpisodes(String show, int season, List<Integer> keys) throws Exception {
        JSONArray episodes = Tmdb.get(show + "/season/" + season).getJSONArray("episodes");
        for (int i = 0; i < episodes.length(); i++) {
            JSONObject episode = episodes.optJSONObject(i);
            int number = episode == null ? 0 : episode.optInt("episode_number");
            if (number > 0 && number <= 9999) keys.add(EpisodeRange.key(season, number));
        }
    }
    static void attach(Activity activity, View card, Tmdb.Title title) {
        if (!supported(title.kind) || title.id <= 0) return;
        card.setOnLongClickListener(v -> { show(activity, v, anchor(v), title, null, false, true, () -> TvUi.refreshSeen(card)); return true; });
    }
    static Rect anchor(View view) {
        int[] at = new int[2]; view.getLocationInWindow(at);
        return new Rect(at[0], at[1], at[0] + view.getWidth(), at[1] + view.getHeight());
    }
    static void show(Activity activity, View parent, Rect anchor, Tmdb.Title title, UpNext.Item continuing,
                     boolean light, boolean held, Runnable changed) {
        show(activity, parent, anchor, title, continuing, light, held, changed, null);
    }
    static void show(Activity activity, View parent, Rect anchor, Tmdb.Title title, UpNext.Item continuing,
                     boolean light, boolean held, Runnable changed, StreamsActivity.Hero hero) {
        if (!supported(title.kind)) return;
        new Session(activity, parent, new Rect(anchor), title, continuing, light, changed, hero).show(held);
    }
    private static final class Session {
        final Activity activity; final View parent; final Rect anchor;
        final UpNext.Item continuing; final boolean light; final Runnable changed;
        final StreamsActivity.Hero hero;
        final AccountState owner = NoiroAccount.current();
        Tmdb.Title title;
        Session(Activity activity, View parent, Rect anchor, Tmdb.Title title, UpNext.Item continuing, boolean light,
                Runnable changed, StreamsActivity.Hero hero) {
            this.activity=activity;this.parent=parent;this.anchor=anchor;this.title=title;this.continuing=continuing;this.light=light;this.changed=changed;
            this.hero = hero;
        }
        boolean current() {
            return currentOwner() && parent.isAttachedToWindow() && parent.getWindowVisibility() == View.VISIBLE;
        }
        private boolean currentOwner() {
            return !activity.isFinishing() && !activity.isDestroyed() && NoiroAccount.current().owns(owner.authKey, owner.uid)
                    && (continuing == null || continuing.viewer.equals(StudioContinue.viewer(activity, owner)));
        }
        void toast(String text) { if(current())Toast.makeText(activity,text,Toast.LENGTH_SHORT).show(); }
        void show(boolean held) {
            if(!current())return;
            List<String> labels=new ArrayList<>();List<Runnable> actions=new ArrayList<>();
            if (continuing != null && continuing.playable()) {
                labels.add(continuing.action() + " · " + continuing.detail());
                actions.add(() -> StreamsActivity.resume(activity, continuing, title.name, hero));
            }
            labels.add("Open details");actions.add(()->resolve(()->DetailActivity.open(activity,title.kind,title.id)));
            addContinueEpisodeWatchActions(activity, continuing, title.id, labels, actions, changed);
            labels.add(TrailerPlaybackPolicy.usesYouTubeApp() ? "Trailer on YouTube" : "Play trailer");actions.add(this::trailer);
            labels.add("My list");actions.add(this::list);
            if (continuing == null || !"series".equals(continuing.type)) {
                if (title.id > 0 || continuing != null) addTitleWatchAction(labels, actions);
            }
            if (continuing != null && "series".equals(continuing.type)) {
                labels.add("Hide from Continue Watching on this TV");
                actions.add(() -> {
                    if (UpNext.setHidden(activity, owner, continuing, title.id, true)) changed.run();
                });
            }
            TvUi.popover(activity,parent,anchor,title.name,labels.toArray(new String[0]),which->{if(current())actions.get(which).run();},light,held);
        }
        void addTitleWatchAction(List<String> labels, List<Runnable> actions) {
            boolean seen = title.id>0 && Tmdb.isSeen(activity,title.kind,title.id)
                    || continuing!=null && UpNext.isHidden(activity,owner,continuing);
            labels.add(seen?"Mark as unseen on this TV":"Mark as seen on this TV");
            actions.add(()->{
                boolean mark = !(title.id>0 && Tmdb.isSeen(activity,title.kind,title.id)
                        || continuing!=null && UpNext.isHidden(activity,owner,continuing));
                if(continuing!=null && !UpNext.setHidden(activity,owner,continuing,title.id,mark)){
                    toast("Couldn't save this TV's watch status.");return;
                }
                if(title.id>0) Tmdb.setSeen(activity,title,mark);
                changed.run();
                // A newly arrived Up Next item may not have TMDB metadata yet.
                // Resolve after the immediate local dismissal so the detail-screen Undo still works.
                if(mark && continuing!=null && title.id<=0) new Thread(()->{
                    try{
                        ensureTitle();
                        if(NoiroAccount.current().owns(owner.authKey,owner.uid)){
                            Tmdb.setSeen(activity,title,true);
                            UpNext.setHidden(activity,owner,continuing,title.id,true);
                        }
                    }catch(Exception ignored){ /* IMDb-based dismissal remains valid offline. */ }
                },"up-next-seen-lookup").start();
            });
        }
        interface Work { void run() throws Exception; }
        void background(Work work, String error) {
            toast("Please wait…");
            new Thread(()->{try{if(current())work.run();}catch(Exception unavailable){activity.runOnUiThread(()->toast(error));}},"media-action").start();
        }
        void resolve(Runnable action) {
            if(title.id>0){if(current())action.run();return;}
            background(()->{ensureTitle();activity.runOnUiThread(()->{if(current())action.run();});},"Couldn't load this title. Try again.");
        }
        void ensureTitle() throws Exception {
            if(title.id>0)return;
            if(continuing==null)throw new IllegalArgumentException();
            JSONObject data=Tmdb.get("/find/"+continuing.id+"?external_source=imdb_id");
            JSONArray matches=data.optJSONArray("tv".equals(title.kind)?"tv_results":"movie_results");
            JSONObject hit=matches==null||matches.length()==0?null:matches.optJSONObject(0);
            if(hit==null||hit.optInt("id")<=0)throw new IllegalArgumentException();
            title=new Tmdb.Title(title.kind,hit.optInt("id"),title.name,hit.optString("poster_path",""),hit.optString("backdrop_path",""),"",hit.optDouble("vote_average",0));
        }
        void list() {
            if(!current())return;
            TvUi.popover(activity,parent,anchor,"My list · "+title.name,new String[]{"Add to My list","Remove from My list"},which->background(()->{
                ensureTitle();if(!current())return;Tmdb.setWatchlist(activity,title,which==0);
                activity.runOnUiThread(()->{if(current()){changed.run();toast(which==0?"Added to My list":"Removed from My list");}});
            },"Couldn't update My list. Try again."),light);
        }
        void trailer() {
            String error = "Couldn't load this trailer. Please try again later.";
            if (TrailerPlaybackPolicy.usesYouTubeApp()) {
                background(() -> {
                    ensureTitle();
                    if (!current()) return;
                    JSONObject data = Tmdb.get("/" + title.kind + "/" + title.id + "?append_to_response=videos");
                    String key = TrailerResolver.youtubeKey(data);
                    activity.runOnUiThread(() -> { if (current()) YouTubeTrailer.open(activity, key); });
                }, error);
                return;
            }
            if (!current()) return;
            String name = title.name + " · Trailer";
            TrailerLoading.resolve(activity, this::currentOwner, this::nativeTrailer,
                    source -> NoiroPlayerActivity.openTrailer(activity, source, title.key(), name),
                    () -> Toast.makeText(activity, error, Toast.LENGTH_LONG).show());
        }

        private TrailerResolver.Result nativeTrailer() throws Exception {
            String imdb = continuing == null ? "" : continuing.id;
            String key = null;
            if (Tmdb.hasKey()) {
                try {
                    ensureTitle();
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    JSONObject data = Tmdb.get("/" + title.kind + "/" + title.id + "?append_to_response=videos,external_ids");
                    key = TrailerResolver.youtubeKey(data);
                    JSONObject external = data.optJSONObject("external_ids");
                    String mapped = data.optString("imdb_id");
                    if (!FreeCatalog.imdb(mapped) && external != null) mapped = external.optString("imdb_id");
                    if (!FreeCatalog.imdb(imdb) && FreeCatalog.imdb(mapped)) imdb = mapped;
                } catch (InterruptedException stopped) { throw stopped; }
                catch (Exception ignored) { /* Continue with the IMDb ID the Media card already has. */ }
            }
            return TrailerResolver.resolve(key != null ? key : FreeCatalog.trailerKey(title.kind, imdb), imdb);
        }
    }
}
