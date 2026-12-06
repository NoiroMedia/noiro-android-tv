package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** A season's episodes in the fixed-hero catalog. */
public class SeasonActivity extends Activity {
    private static final String SERIES = "series", SEASON = "season", NAME = "name", IMDB = "imdb";

    static void open(Context c, int series, int season, String seriesName) {
        open(c, series, season, seriesName, "");
    }

    static void open(Context c, int series, int season, String seriesName, String imdb) {
        c.startActivity(new Intent(c, SeasonActivity.class).putExtra(SERIES, series).putExtra(SEASON, season)
                .putExtra(NAME, seriesName).putExtra(IMDB, imdb));
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private EpisodeWatched marks;
    private final List<Integer> seasonKeys = new ArrayList<>();
    private KodiHomeView results;
    private Thread loader;
    private int series, season;
    private String seriesName, heading, imdb;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (KidsMode.blockAdultScreen(this)) return;
        Ui.init(this);
        series = getIntent().getIntExtra(SERIES, 0);
        season = getIntent().getIntExtra(SEASON, 1);
        seriesName = getIntent().getStringExtra(NAME);
        if (seriesName == null) seriesName = "";
        imdb = getIntent().getStringExtra(IMDB);
        String seasonName = season == 0 ? Ui.tr("Especiais", "Specials") : Ui.tr("Temporada ", "Season ") + season;
        heading = seriesName.isEmpty() ? seasonName : seriesName + " · " + seasonName;
        results = new KodiHomeView(this, this::openStreams, this::finish, null, null);
        results.setResultPrimaryLabel(Ui.tr("Escolher fontes", "Choose streams"));
        marks = new EpisodeWatched(this, imdb, series, this::episodeRange);
        results.setResultTileDecoration((tile, ep) ->
                marks.bind(tile, season, ep.id, ep.name, ep.overview, () -> rate(ep)));
        setContentView(results);
        results.startResults(heading, false);

        loader = new Thread(() -> {
            try {
                JSONObject data = Tmdb.get("/tv/" + series + "/season/" + season);
                List<StudioHome.Card> episodes = episodes(data);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    results.resultCards(0, heading, episodes, null, null);
                    if (episodes.isEmpty()) {
                        results.resultMessage(Ui.tr("Nenhum episódio disponível.", "No episodes available."));
                    }
                });
            } catch (Exception unavailable) {
                main.post(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        results.resultMessage(Ui.tr("Não deu para abrir a temporada.", "Couldn't open the season."));
                    }
                });
            }
        }, "noiro-season");
        loader.start();
    }

    private List<StudioHome.Card> episodes(JSONObject data) throws JSONException {
        List<StudioHome.Card> cards = new ArrayList<>();
        JSONArray episodes = data.optJSONArray("episodes");
        String seasonOverview = data.optString("overview", "");
        for (int i = 0; episodes != null && i < episodes.length(); i++) {
            JSONObject episode = episodes.optJSONObject(i);
            int number = episode == null ? 0 : episode.optInt("episode_number");
            if (number <= 0 || number > 9999) continue;
            seasonKeys.add(EpisodeRange.key(season, number));

            String name = episode.optString("name");
            String still = episode.optString("still_path", "");
            if ("null".equals(still) || !still.startsWith("/")) still = "";
            String airDate = episode.optString("air_date");
            if (airDate.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                airDate = airDate.substring(8) + "/" + airDate.substring(5, 7) + "/" + airDate.substring(0, 4);
            } else airDate = "";
            double vote = episode.optDouble("vote_average", 0);
            String metadataLine = airDate;
            if (vote > 0) {
                String score = String.format(Ui.locale(), "TMDB ★ %.1f", vote);
                metadataLine = airDate.isEmpty() ? score : airDate + " · " + score;
            }
            int runtime = episode.optInt("runtime");
            String overview = episode.optString("overview", "");
            if (overview.isEmpty() && !seasonOverview.isEmpty()) {
                overview = Ui.tr("Resumo da temporada", "Season overview") + " · " + seasonOverview;
            }
            Tmdb.Title title = new Tmdb.Title("episode", number, number + ". " + name,
                    still, still, metadataLine, vote);
            title.overview = overview;
            JSONObject metadata = new JSONObject().put("year", metadataLine).put("description", overview);
            if (runtime > 0) metadata.put("runtime", runtime + " min");
            cards.add(new StudioHome.Card(title, KodiHomeView.titleArtwork(still, Tmdb.POSTER),
                    KodiHomeView.titleArtwork(still, Tmdb.BACKDROP), metadata));
        }
        return cards;
    }

    private void openStreams(Tmdb.Title episode) {
        StreamsActivity.Hero hero = results.snapshotHero(episode);
        if (hero == null) {
            hero = new StreamsActivity.Hero(episode.name, heading,
                    KodiHomeView.titleArtwork(episode.backdrop, Tmdb.BACKDROP), "", episode.year, "", episode.overview);
        }
        StreamsActivity.open(this, "tv", series, season, episode.id,
                heading + " · " + episode.name, hero);
    }

    private List<Integer> episodeRange(int selected) throws Exception {
        List<Integer> keys = new ArrayList<>(seasonKeys);
        if (selected <= 1) return keys;
        JSONArray seasons = Tmdb.get("/tv/" + series).getJSONArray("seasons");
        for (int i = 0; i < seasons.length(); i++) {
            int earlier = seasons.getJSONObject(i).getInt("season_number");
            if (earlier <= 0 || earlier >= selected) continue;
            JSONArray episodes = Tmdb.get("/tv/" + series + "/season/" + earlier).getJSONArray("episodes");
            for (int n = 0; n < episodes.length(); n++) {
                keys.add(EpisodeRange.key(earlier, episodes.getJSONObject(n).getInt("episode_number")));
            }
        }
        return keys;
    }

    private void rate(Tmdb.Title episode) {
        if (!Tmdb.signedIn(this)) {
            Toast.makeText(this, Ui.tr("As notas da conta não estão disponíveis.", "Account ratings are unavailable."),
                    Toast.LENGTH_LONG).show();
            return;
        }
        String[] items = new String[10];
        for (int i = 0; i < 10; i++) items[i] = "★ " + (10 - i);
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(episode.name)
                .setItems(items, (dialog, which) -> new Thread(() -> {
                    try {
                        Tmdb.rateEpisode(this, series, season, episode.id, 10 - which);
                        marks.rememberRating(season, episode.id);
                    } catch (Exception unavailable) {
                        main.post(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                Toast.makeText(this, Ui.tr("Não deu para salvar a nota.", "Couldn't save the rating."),
                                        Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                }, "noiro-episode-rating").start())
                .show();
    }

    @Override protected void onResume() {
        super.onResume();
        if (results == null) return;
        results.resume();
        marks.resume();
    }

    @Override protected void onPause() {
        if (results != null) results.pause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (loader != null) loader.interrupt();
        if (results != null) results.destroy();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (results == null || !results.back()) super.onBackPressed();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && results != null && (results.findFocus() == null || results.findFocus() == results)) {
            results.focusResults();
        }
    }
}
