package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/** A fixed movie or episode hero above one selectable row of Stremio sources. */
public class StreamsActivity extends Activity {
    private static final int SOURCES_PER_PAGE = 32;
    private static final Pattern LINK = Pattern.compile("(?i)\\b(?:[a-z][a-z0-9+.-]*://|magnet:)\\S+");
    private static final Pattern LINE_BREAK = Pattern.compile("\\s*\\R\\s*");
    private static final String RESUME_SCOPE = "resumeScope";

    /** Display metadata only. Playback sources and request headers stay in memory. */
    static final class Hero {
        final String name, context, backdrop, logo, metadata, imdbRating, synopsis;

        Hero(String name, String context, String backdrop, String logo, String metadata, String imdbRating, String synopsis) {
            this.name = displayText(name, 240);
            this.context = displayText(context, 240);
            this.backdrop = StreamPolicy.web(backdrop, true) ? backdrop : "";
            this.logo = StreamPolicy.web(logo, true) ? logo : "";
            this.metadata = displayText(metadata, 500);
            this.imdbRating = displayText(imdbRating, 16);
            this.synopsis = displayText(synopsis, 4000);
        }

        private void put(Intent intent) {
            Bundle values = new Bundle();
            values.putString("name", name);
            values.putString("context", context);
            values.putString("backdrop", backdrop);
            values.putString("logo", logo);
            values.putString("metadata", metadata);
            values.putString("imdbRating", imdbRating);
            values.putString("synopsis", synopsis);
            intent.putExtra("hero", values);
        }

        private static Hero read(Intent intent, String title, String context) {
            Bundle values = intent.getBundleExtra("hero");
            if (values == null) return new Hero(title, context, "", "", "", "", "");
            return new Hero(prefer(values.getString("name", ""), title), prefer(values.getString("context", ""), context),
                    values.getString("backdrop"), values.getString("logo"), values.getString("metadata"),
                    values.getString("imdbRating"), values.getString("synopsis"));
        }
    }

    static void open(Context c, String kind, int tmdbId, int season, int episode, String title) {
        open(c, kind, tmdbId, season, episode, title, null);
    }

    static void open(Context c, String kind, int tmdbId, int season, int episode, String title, Hero hero) {
        Intent intent = new Intent(c, StreamsActivity.class).putExtra("kind", kind).putExtra("id", tmdbId)
                .putExtra("season", season).putExtra("episode", episode).putExtra("title", title);
        if (hero != null) hero.put(intent);
        c.startActivity(intent);
    }

    static void resume(Context c, UpNext.Item item, String title) {
        resume(c, item, title, null);
    }

    static void resume(Context c, UpNext.Item item, String title, Hero hero) {
        if (!UpNextPolicy.valid(item.type, item.id, item.videoId)) return;
        AccountState owner = NoiroAccount.current();
        if (!owner.signedIn() || !item.viewer.equals(StudioContinue.viewer(c, owner))) return;
        Intent intent = new Intent(c, StreamsActivity.class).putExtra("type", item.type).putExtra("videoId", item.videoId)
                .putExtra("title", title).putExtra("positionMs", item.next ? 0 : item.positionMs)
                .putExtra("resumePercent", item.next ? 0 : item.progress)
                .putExtra(RESUME_SCOPE, PlaybackScope.resumeBinding(owner, item.viewer));
        if (hero != null) hero.put(intent);
        c.startActivity(intent);
    }

    /** Save only a typed title selection across login, never playback URLs, headers or arbitrary intents. */
    static Intent loginIntent(Context context, Intent selection) {
        Intent login = new Intent(context, OnboardingActivity.class);
        Intent target = continuation(context, selection);
        if (target != null) login.putExtra("after_login", "streams").putExtra("stream_selection", target.getExtras());
        return login;
    }

    static Intent afterLogin(Context context, Intent login) {
        if (!"streams".equals(login.getStringExtra("after_login"))) return null;
        try {
            Bundle selection = login.getBundleExtra("stream_selection");
            return selection == null ? null : continuation(context, new Intent().putExtras(selection));
        } catch (RuntimeException malformed) { return null; }
    }

    private static Intent continuation(Context context, Intent selection) {
        if (selection.hasExtra(RESUME_SCOPE)) return null;
        String type = "movie".equals(selection.getStringExtra("kind"))
                || "movie".equals(selection.getStringExtra("type")) ? "movie" : "series";
        String pointer = selection.getStringExtra("videoId");
        Intent target = new Intent(context, StreamsActivity.class);
        if (pointer != null) {
            if (!UpNextPolicy.valid(type, pointer.split(":", 2)[0], pointer)) return null;
            target.putExtra("type", type).putExtra("videoId", pointer);
        } else {
            int id = selection.getIntExtra("id", 0), season = selection.getIntExtra("season", 0), episode = selection.getIntExtra("episode", 0);
            if (id <= 0 || season < 0 || season > 999 || episode < 0 || episode > 9999
                    || "series".equals(type) && episode == 0) return null;
            target.putExtra("kind", "movie".equals(type) ? "movie" : "tv").putExtra("id", id)
                    .putExtra("season", season).putExtra("episode", episode);
        }
        String title = displayText(selection.getStringExtra("title"), 400);
        target.putExtra("title", title);
        Hero.read(selection, title, "movie".equals(type) ? "Movie" : "Episode").put(target);
        return target;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<StudioHome.Card> cards = new ArrayList<>();
    private KodiHomeView results;
    private TextView sourcePreview;
    private int generation;
    private Thread worker, artworkWorker, filterWorker;
    private int filterGeneration;
    private PlaybackScope playbackScope;
    private String type, videoId, title, catalogLabel;
    private boolean loading, filtering;
    private Hero hero;
    private List<StremioStreams.Source> sources = Collections.emptyList();
    private List<Integer> visibleSourceIndices = Collections.emptyList();
    private SharedPreferences filterPreferences;
    private String filterScope, sourceQuality = "";
    private int sourceFailures;
    private StreamFilter filter = StreamFilter.ALL;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (KidsMode.blockAdultScreen(this)) return;
        Ui.init(this);
        Intent intent = getIntent();
        AccountState owner = NoiroAccount.current();
        if (!AppAccess.ready(this)) {
            startActivity(loginIntent(this, intent));
            finish();
            return;
        }
        String viewer = StudioContinue.viewer(this, owner);
        playbackScope = PlaybackScope.open(owner, viewer, intent.getStringExtra(RESUME_SCOPE),
                intent.getLongExtra("positionMs", 0), intent.getDoubleExtra("resumePercent", 0));
        if (playbackScope == null || !current()) {
            finish();
            return;
        }
        filterPreferences = getSharedPreferences("source-filters", MODE_PRIVATE);
        filterScope = owner.uid.length() + ":" + owner.uid + ":" + viewer + ":";
        filter = new StreamFilter(StreamFilter.Resolution.stored(filterPreferences.getString(filterScope + "resolution", "")),
                filterPreferences.getString(filterScope + "include", ""),
                filterPreferences.getString(filterScope + "exclude", ""));
        title = prefer(displayText(intent.getStringExtra("title"), 400), streamsLabel());
        type = "movie".equals(intent.getStringExtra("kind")) || "movie".equals(intent.getStringExtra("type"))
                ? "movie" : "series";
        String context = "movie".equals(type) ? Ui.tr("Filme", "Movie") : Ui.tr("Episódio", "Episode");
        hero = Hero.read(intent, title, context);
        results = new KodiHomeView(this, this::openSource, this::finish, null, null);
        results.setResultLandscapeOnly();
        results.setResultPrimaryIcon("apps");
        results.setResultVersionBadge("");
        float k = TvUi.k(this);
        sourcePreview = TvUi.text(this, k, 24, Ui.medium, TvUi.INK);
        sourcePreview.setGravity(Gravity.CENTER_VERTICAL);
        sourcePreview.setMaxLines(2);
        sourcePreview.setEllipsize(TextUtils.TruncateAt.END);
        sourcePreview.setPadding(Math.round(22 * k), Math.round(12 * k), Math.round(22 * k), Math.round(12 * k));
        sourcePreview.setBackground(TvUi.round(0xE8182533, 14 * k));
        sourcePreview.setVisibility(View.INVISIBLE);
        sourcePreview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        results.setResultFocusDetails(sourcePreview);
        results.setResultTileDecoration(this::decorateSourceTile);
        setContentView(results);
        results.startResults(streamsLabel(), false);
        StudioHome.Card featured = heroCard(hero);
        results.pinResultHero(featured, heroDetails(featured), hero.context, streamsLabel(), this::selectSources, this::showOptions);
        load();
        loadArtworkFallback();
    }

    private boolean current() {
        return !isFinishing() && !isDestroyed() && !KidsMode.active(this)
                && playbackScope.current(NoiroAccount.current(), StudioContinue.viewer(this, playbackScope.owner));
    }

    private static String streamsLabel() {
        return Ui.tr("Fontes", "Sources");
    }

    private void selectSources() {
        if (loading || filtering || !visibleSourceIndices.isEmpty()) results.focusResults();
        else if (!sources.isEmpty()) setFilter(StreamFilter.ALL);
        else load();
    }

    private void load() {
        if (loading || !current()) return;
        loading = true;
        int run = ++generation;
        clearSourceRow();
        sources = Collections.emptyList();
        results.setResultPrimaryLabel(streamsLabel());
        results.setResultVersionBadge("");
        refreshHero(hero);
        results.resultMessage(Ui.tr("Buscando fontes dos seus add-ons do Stremio…", "Finding streams from your Stremio add-ons…"));
        worker = new Thread(() -> {
            try {
                String pointer = resolveVideoId();
                main.post(() -> {
                    if (current() && generation == run) videoId = pointer;
                });
                StremioStreams.Result loaded = StremioStreams.load(playbackScope.owner, type, pointer);
                String quality = HeroVersion.bestLabel(getWindowManager().getDefaultDisplay(), loaded.sources);
                main.post(() -> {
                    if (current() && generation == run) show(loaded, quality);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (!current() || generation != run) return;
                    loading = false;
                    showMessage(error instanceof IllegalArgumentException
                            ? Ui.tr("Este título não tem um ID de filme ou episódio compatível.",
                                    "This title has no supported IMDb movie or episode ID.")
                            : Ui.tr("Não foi possível carregar seus add-ons. Verifique a conexão e a conta do Stremio.",
                                    "Couldn't load your add-ons. Check your connection and Stremio sign-in."));
                });
            }
        }, "stremio-streams");
        worker.start();
    }

    private String resolveVideoId() throws Exception {
        Intent intent = getIntent();
        String pointer = intent.getStringExtra("videoId");
        if (pointer != null) {
            if (!UpNextPolicy.valid(type, pointer.split(":", 2)[0], pointer)) throw new IllegalArgumentException();
            return pointer;
        }
        int id = intent.getIntExtra("id", 0), episode = intent.getIntExtra("episode", 0);
        if (id <= 0 || ("series".equals(type) && episode <= 0)) throw new IllegalArgumentException();
        JSONObject external = Tmdb.get("/" + tmdbKind() + "/" + id + "/external_ids");
        return StreamPolicy.videoId(external.optString("imdb_id"), intent.getIntExtra("season", 0), episode);
    }

    private String tmdbKind() {
        return "movie".equals(type) ? "movie" : "tv";
    }

    private void show(StremioStreams.Result result, String quality) {
        loading = false;
        sources = result.sources;
        sourceQuality = quality;
        sourceFailures = result.failures;
        if (sources.isEmpty()) {
            showMessage(result.addons == 0
                    ? Ui.tr("Nenhum add-on compatível. Gerencie seus add-ons do Stremio e tente novamente.",
                            "No compatible stream add-ons found. Manage your Stremio add-ons and retry.")
                    : Ui.tr("Nenhuma fonte encontrada para este título.", "No streams found for this title."));
            return;
        }
        renderSources();
    }

    private void clearSourceRow() {
        filterGeneration++;
        if (filterWorker != null) filterWorker.interrupt();
        filterWorker = null;
        filtering = false;
        cards.clear();
        visibleSourceIndices = Collections.emptyList();
        setSourcePreview(null, "");
        results.resultCards(0, streamsLabel(), cards, null, null);
    }

    private void renderSources() {
        clearSourceRow();
        if (!filter.active()) {
            List<Integer> indices = new ArrayList<>(sources.size());
            for (int i = 0; i < sources.size(); i++) indices.add(i);
            showFilteredSources(indices);
            return;
        }
        filtering = true;
        int run = filterGeneration;
        StreamFilter selected = filter;
        List<StremioStreams.Source> loaded = sources;
        results.setResultPrimaryLabel(streamsLabel());
        results.setResultVersionBadge("");
        refreshHero(hero);
        results.resultMessage(filterText(R.string.stream_filter_loading));
        filterWorker = new Thread(() -> {
            List<Integer> indices = new ArrayList<>();
            for (int i = 0; i < loaded.size(); i++) {
                if (Thread.currentThread().isInterrupted()) return;
                StremioStreams.Source source = loaded.get(i);
                ReleaseQuality advertised = advertisedQuality(source);
                String metadata = sourceText(source.addon, 60) + "\n" + sourceText(source.name, 600) + "\n"
                        + sourceDescription(source) + "\n" + sourceText(source.filename, 600) + "\n"
                        + (advertised == null ? "" : advertised.label());
                if (selected.matches(metadata, advertised)) indices.add(i);
            }
            main.post(() -> {
                if (!current() || run != filterGeneration) return;
                filterWorker = null;
                filtering = false;
                showFilteredSources(indices);
            });
        }, "noiro-source-filter");
        filterWorker.start();
    }

    private void showFilteredSources(List<Integer> indices) {
        visibleSourceIndices = indices;
        results.setResultVersionBadge(filter.active() ? "" : sourceQuality);
        results.setResultPrimaryLabel(indices.isEmpty() ? filterText(R.string.stream_filter_clear) : streamsLabel());
        refreshHero(hero);
        if (indices.isEmpty()) {
            results.resultMessage(filterText(R.string.stream_filter_no_results));
            results.focusResults();
            return;
        }
        catalogLabel = streamsLabel() + " · " + indices.size() + (filter.active() ? " / " + sources.size() : "");
        if (sourceFailures > 0) catalogLabel += " · " + sourceFailures
                + Ui.tr(" add-ons indisponíveis", " add-ons unavailable");
        appendSources(indices, 0);
    }

    private static ReleaseQuality advertisedQuality(StremioStreams.Source source) {
        return ReleaseQuality.parse(sourceText(source.filename, 600), sourceText(source.name, 600),
                sourceText(source.description, 1200), StreamFilter.ADVERTISED);
    }

    private void showMessage(String message) {
        results.setResultPrimaryLabel(Ui.tr("Tentar novamente", "Retry"));
        refreshHero(hero);
        results.resultMessage(message);
    }

    private void appendSources(List<Integer> indices, int expectedCount) {
        if (!current() || indices != visibleSourceIndices || cards.size() != expectedCount) return;
        int end = Math.min(indices.size(), expectedCount + SOURCES_PER_PAGE);
        for (int position = expectedCount; position < end; position++) {
            int index = indices.get(position);
            StremioStreams.Source source = sources.get(index);
            ReleaseQuality advertised = advertisedQuality(source);
            String name = advertised == null ? firstLine(sourceText(source.name, 100)) : advertised.label();
            String addon = prefer(firstLine(sourceText(source.addon, 60)), Ui.tr("Add-on", "Add-on"));
            String heading = name.isEmpty() || addon.equals(name) ? addon : addon + " · " + name;
            String description = sourceDescription(source);
            Tmdb.Title entry = new Tmdb.Title("stream", index + 1, heading, "", "", "", 0);
            entry.overview = description;
            String action = source.needsStremio ? Ui.tr("Abrir no Stremio", "Open in Stremio")
                    : Ui.tr("Assistir no Noiro", "Play in Noiro");
            cards.add(new StudioHome.Card(entry, "", "", new JSONObject(Map.of("action", action))));
        }
        results.resultCards(0, catalogLabel, cards, end < indices.size() ? () -> appendSources(indices, end) : null, null);
    }

    private static String sourceDescription(StremioStreams.Source source) {
        return prefer(sourceText(source.description, 1200), sourceText(source.filename, 400));
    }

    private void decorateSourceTile(TvUi.CatalogTile tile, Tmdb.Title entry) {
        StremioStreams.Source source = sources.get(entry.id - 1);
        String filename = sourceText(source.filename, 600);
        String name = sourceText(source.name, 600);
        String overview = entry.overview;
        String fullLabel = prefer(filename, overview.length() >= name.length() ? overview : name);
        String preview = LINE_BREAK.matcher(fullLabel).replaceAll(" · ");
        if (preview.length() <= 45 && (entry.name.contains(preview) || overview.contains(preview))) preview = "";
        String focusText = preview;
        if (!focusText.isEmpty() && !entry.name.contains(fullLabel) && !overview.contains(fullLabel)) {
            tile.setContentDescription(tile.getContentDescription() + "\n" + focusText);
        }
        tile.setOnTileFocusChange((view, focused) -> {
            if (focused) setSourcePreview(view, focusText);
            else if (sourcePreview.getTag() == view) setSourcePreview(null, "");
        });
        tile.setOnLongClickListener(view -> {
            showSourceInfo(entry);
            return true;
        });
    }

    private void setSourcePreview(View tile, String text) {
        sourcePreview.setTag(tile);
        sourcePreview.setText(text);
        sourcePreview.setVisibility(text.isEmpty() ? View.INVISIBLE : View.VISIBLE);
    }

    private void showSourceInfo(Tmdb.Title entry) {
        if (!current()) return;
        int index = entry.id - 1;
        if (index < 0 || index >= sources.size()) return;
        StremioStreams.Source source = sources.get(index);
        List<String> lines = new ArrayList<>();
        String name = sourceText(source.name, 200);
        if (!name.isEmpty() && !entry.name.contains(name)) lines.add(name);
        String filename = sourceText(source.filename, 600);
        if (!filename.isEmpty() && !entry.overview.contains(filename) && !filename.equals(name)) lines.add(filename);
        if (!entry.overview.isEmpty()) lines.add(entry.overview);
        if (lines.isEmpty()) lines.add(source.needsStremio ? Ui.tr("Abrir no Stremio", "Open in Stremio")
                : Ui.tr("Assistir no Noiro", "Play in Noiro"));
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(entry.name).setMessage(TextUtils.join("\n\n", lines))
                .setPositiveButton("OK", null).show();
    }

    private void loadArtworkFallback() {
        Intent intent = getIntent();
        String pointer = intent.getStringExtra("videoId");
        boolean continuingEpisode = "series".equals(type) && pointer != null;
        Hero initial = hero;
        if (!continuingEpisode && !initial.backdrop.isEmpty() && !initial.metadata.isEmpty()) return;
        artworkWorker = new Thread(() -> {
            try {
                Hero replacement = lookupHero(intent, pointer, continuingEpisode, initial);
                main.post(() -> {
                    if (current() && replacement != null) refreshHero(replacement);
                });
            } catch (Exception ignored) { /* The inherited hero and the source picker remain available. */ }
        }, "stremio-title-artwork");
        artworkWorker.start();
    }

    private Hero lookupHero(Intent intent, String pointer, boolean continuingEpisode, Hero initial) throws Exception {
        int id = intent.getIntExtra("id", 0);
        int season = intent.getIntExtra("season", 0), episode = intent.getIntExtra("episode", 0);
        if (id <= 0 && pointer != null) {
            String[] parts = pointer.split(":");
            if (!UpNextPolicy.valid(type, parts[0], pointer)) return null;
            JSONObject match = StudioHome.tmdbMatch(parts[0], tmdbKind());
            if (match != null) id = match.optInt("id");
            if (continuingEpisode) {
                season = Integer.parseInt(parts[1]);
                episode = Integer.parseInt(parts[2]);
            }
        }
        if (id <= 0) return null;
        String path = "/" + tmdbKind() + "/" + id;
        JSONObject data = Tmdb.get(path);
        String mediaBackdrop = KodiHomeView.titleArtwork(data.optString("backdrop_path"), Tmdb.BACKDROP);
        if ("movie".equals(type)) {
            return new Hero(initial.name, initial.context, prefer(initial.backdrop, mediaBackdrop), initial.logo,
                    prefer(initial.metadata, movieMetadata(data)), initial.imdbRating,
                    prefer(initial.synopsis, data.optString("overview", "")));
        }
        if (episode <= 0) return null;
        JSONObject exact = Tmdb.get(path + "/season/" + season + "/episode/" + episode);
        String still = KodiHomeView.titleArtwork(exact.optString("still_path"), Tmdb.BACKDROP);
        String backdrop = continuingEpisode ? prefer(still, prefer(initial.backdrop, mediaBackdrop))
                : prefer(initial.backdrop, prefer(still, mediaBackdrop));
        String context = initial.context;
        String name = initial.name;
        if (continuingEpisode) {
            context = prefer(data.optString("name"), context) + " · " + UpNextPolicy.episode(pointer);
            name = prefer(exact.optString("name"), name);
        }
        String synopsis = exact.optString("overview", "");
        return new Hero(name, context, backdrop, continuingEpisode ? "" : initial.logo,
                continuingEpisode ? episodeMetadata(exact) : prefer(initial.metadata, episodeMetadata(exact)),
                continuingEpisode ? "" : initial.imdbRating,
                continuingEpisode ? synopsis : prefer(initial.synopsis, synopsis));
    }

    private static String movieMetadata(JSONObject data) {
        List<String> details = new ArrayList<>();
        String date = data.optString("release_date");
        if (date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) details.add(date.substring(0, 4));
        JSONArray genres = data.optJSONArray("genres");
        List<String> names = new ArrayList<>();
        for (int i = 0; genres != null && i < Math.min(2, genres.length()); i++) {
            JSONObject genre = genres.optJSONObject(i);
            if (genre != null) names.add(genre.optString("name"));
        }
        if (!names.isEmpty()) details.add(TextUtils.join(", ", names));
        int runtime = data.optInt("runtime");
        if (runtime > 0) details.add(runtime + " min");
        return TextUtils.join(" · ", details);
    }

    private static String episodeMetadata(JSONObject data) {
        List<String> details = new ArrayList<>();
        String airDate = data.optString("air_date");
        if (airDate.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) details.add(airDate);
        int runtime = data.optInt("runtime");
        if (runtime > 0) details.add(runtime + " min");
        return TextUtils.join(" · ", details);
    }

    private StudioHome.Card heroCard(Hero info) {
        String kind = "movie".equals(type) ? "movie" : "episode";
        int id = getIntent().getIntExtra("id", 0);
        JSONObject metadata = new JSONObject(Map.of("description", info.synopsis, "year", info.metadata,
                "imdbRating", info.imdbRating, "logo", info.logo));
        // The displayed artwork is already resolved at the caller or by this screen's exact title lookup.
        return new StudioHome.Card("stream-title:" + id, info.name, kind, "", info.backdrop, info.logo,
                "", info.synopsis, true, false, null, metadata);
    }

    private static StudioHome.Hero heroDetails(StudioHome.Card card) {
        return new StudioHome.Hero(card.metadata);
    }

    private void refreshHero(Hero info) {
        hero = info;
        StudioHome.Card featured = heroCard(info);
        results.updatePinnedResultHero(featured, heroDetails(featured), info.context);
    }

    private static String prefer(String value, String fallback) {
        return value == null || value.isEmpty() || value.equals("null") ? fallback : value;
    }

    private static String displayText(String value, int max) {
        if (value == null || value.equals("null")) return "";
        String text = value.trim();
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    private static String sourceText(String value, int max) {
        return value == null ? "" : displayText(LINK.matcher(value).replaceAll(""), max);
    }

    private static String firstLine(String value) {
        return value.split("\\R", 2)[0].trim();
    }

    private String filterText(int id) { return Ui.string(this, id); }

    private void showOptions() {
        if (!current()) return;
        boolean canApprove = AppIdentity.appFirst(this) && videoId != null;
        List<String> options = new ArrayList<>();
        options.add(filterText(R.string.stream_filter_title));
        options.add(Ui.tr("Tentar novamente", "Retry"));
        if (canApprove) options.add(Ui.string(this, R.string.kids_approve_title));
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(streamsLabel()).setItems(options.toArray(new String[0]), (dialog, index) -> {
                    if (index == 0) showFilterOptions();
                    else if (index == 2) approveForKids();
                    else {
                        if (loading && worker != null) worker.interrupt();
                        loading = false;
                        load();
                    }
                }).show();
    }

    private void approveForKids() {
        if (!current() || !AppIdentity.appFirst(this) || videoId == null) return;
        KidsProfileStore kids = new KidsProfileStore(this);
        if (!kids.configured()) { KidsActivity.manage(this); return; }
        String id = videoId;
        String name = displayText("series".equals(type) ? title + " · " + hero.context : title, KidsProfilePolicy.NAME_LIMIT);
        KidsPinDialog.show(this, R.string.kids_approve_title, name, KidsPinDialog.Mode.ENTER, kids,
                (pin, unused) -> !current() ? KidsProfileStore.Result.STORAGE_ERROR : kids.approve(pin, type, id, name),
                () -> KidsPinDialog.notify(this, R.string.kids_approved));
    }

    private String[] resolutions() {
        return new String[]{filterText(R.string.stream_filter_any), filterText(R.string.stream_filter_720),
                filterText(R.string.stream_filter_1080), filterText(R.string.stream_filter_4k)};
    }

    private String termOption(boolean include) {
        return filterText(include ? R.string.stream_filter_include : R.string.stream_filter_exclude) + " · "
                + filterText(filter.hasTerms(include) ? R.string.stream_filter_enabled : R.string.stream_filter_disabled);
    }

    private void showFilterOptions() {
        if (!current()) return;
        String[] choices = {filterText(R.string.stream_filter_resolution) + " · " + resolutions()[filter.resolution.ordinal()],
                termOption(true), termOption(false), filterText(R.string.stream_filter_presets),
                filterText(R.string.stream_filter_clear)};
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(filterText(R.string.stream_filter_title))
                .setItems(choices, (dialog, option) -> {
                    if (option == 0) showResolutions();
                    else if (option == 3) showPresets();
                    else if (option == 4) setFilter(StreamFilter.ALL);
                    else editKeywords(option == 1);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void showResolutions() {
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(filterText(R.string.stream_filter_resolution))
                .setSingleChoiceItems(resolutions(), filter.resolution.ordinal(), (dialog, index) -> {
                    dialog.dismiss();
                    setFilter(new StreamFilter(StreamFilter.Resolution.values()[index],
                            filter.includedText, filter.excludedText));
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void editKeywords(boolean include) {
        int title = include ? R.string.stream_filter_include : R.string.stream_filter_exclude;
        int help = include ? R.string.stream_filter_include_help : R.string.stream_filter_exclude_help;
        editFilterText(title, help, include ? filter.includedText : filter.excludedText,
                StreamFilter.TERM_INPUT_LIMIT, R.string.stream_filter_save, value -> {
                    setFilter(new StreamFilter(filter.resolution, include ? value : filter.includedText,
                            include ? filter.excludedText : value));
                    return 0;
                });
    }

    private void showPresets() {
        if (!current()) return;
        List<StreamFilterPresets.Preset> presets = readPresets().entries();
        String[] choices = new String[presets.size() + 1];
        for (int i = 0; i < presets.size(); i++) choices[i] = presets.get(i).name;
        choices[presets.size()] = filterText(R.string.stream_filter_preset_new);
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(filterText(R.string.stream_filter_presets))
                .setItems(choices, (dialog, selected) -> {
                    if (selected == presets.size()) namePreset();
                    else showPresetActions(presets.get(selected).name);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void namePreset() {
        if (!current()) return;
        if (readPresets().entries().size() >= StreamFilterPresets.LIMIT) {
            Toast.makeText(this, filterText(R.string.stream_filter_preset_limit), Toast.LENGTH_SHORT).show();
            showPresets();
            return;
        }
        StreamFilter snapshot = filter;
        editFilterText(R.string.stream_filter_preset_name, 0, "", StreamFilterPresets.NAME_LIMIT,
                R.string.stream_filter_preset_new, name -> {
                    StreamFilterPresets presets = readPresets();
                    switch (presets.add(name, snapshot)) {
                        case INVALID_NAME: return R.string.stream_filter_preset_invalid_name;
                        case NAME_IN_USE: return R.string.stream_filter_preset_duplicate;
                        case LIMIT_REACHED: return R.string.stream_filter_preset_limit;
                        default:
                            writePresets(presets);
                            Toast.makeText(this, filterText(R.string.stream_filter_preset_saved), Toast.LENGTH_SHORT).show();
                            return 0;
                    }
                });
    }

    private void showPresetActions(String name) {
        if (!current()) return;
        String[] actions = {filterText(R.string.stream_filter_save), filterText(R.string.stream_filter_preset_update),
                filterText(R.string.stream_filter_preset_delete)};
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog).setTitle(name)
                .setItems(actions, (dialog, action) -> {
                    if (!current()) return;
                    StreamFilterPresets presets = readPresets();
                    if (action == 0) {
                        StreamFilterPresets.Preset preset = presets.get(name);
                        if (preset != null) setFilter(preset.filter);
                    } else if (action == 1) {
                        if (presets.replace(name, filter)) writePresets(presets);
                        showPresets();
                    } else confirmPresetDeletion(name);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void confirmPresetDeletion(String name) {
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(name)
                .setMessage(filterText(R.string.stream_filter_preset_confirm_delete))
                .setPositiveButton(filterText(R.string.stream_filter_preset_delete), (dialog, action) -> {
                    if (!current()) return;
                    StreamFilterPresets presets = readPresets();
                    if (presets.remove(name)) writePresets(presets);
                    showPresets();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private StreamFilterPresets readPresets() {
        StreamFilterPresets presets = new StreamFilterPresets();
        String raw = filterPreferences.getString(filterScope + "presets", "");
        if (raw.isEmpty() || raw.length() > 24_576) return presets;
        try {
            JSONArray entries = new JSONArray(raw);
            for (int i = 0; i < Math.min(StreamFilterPresets.LIMIT, entries.length()); i++) {
                JSONObject preset = entries.optJSONObject(i);
                if (preset != null) presets.add(preset.optString("name"), new StreamFilter(
                        StreamFilter.Resolution.stored(preset.optString("resolution")),
                        preset.optString("include"), preset.optString("exclude")));
            }
        } catch (JSONException malformed) { /* Invalid local settings have no presets. */ }
        return presets;
    }

    private void writePresets(StreamFilterPresets presets) {
        JSONArray entries = new JSONArray();
        for (StreamFilterPresets.Preset preset : presets.entries())
            entries.put(new JSONObject(Map.of("name", preset.name, "resolution", preset.filter.resolution.name(),
                    "include", preset.filter.includedText, "exclude", preset.filter.excludedText)));
        filterPreferences.edit().putString(filterScope + "presets", entries.toString()).apply();
    }

    private void editFilterText(int title, int help, String initial, int limit, int save, Function<String, Integer> onApply) {
        EditText text = new EditText(this);
        text.setSingleLine(true);
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        text.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        text.setText(initial);
        text.setSelection(text.length());
        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(filterText(title)).setView(text)
                .setPositiveButton(filterText(save), null).setNegativeButton(android.R.string.cancel, null);
        if (help != 0) builder.setMessage(filterText(help));
        AlertDialog editor = builder.create();
        editor.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        editor.setOnShowListener(dialog -> {
            editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (!current()) { editor.dismiss(); return; }
                int error = onApply.apply(text.getText().toString());
                if (error != 0) text.setError(filterText(error));
                else editor.dismiss();
            });
            text.requestFocus();
        });
        text.setOnEditorActionListener((view, action, key) -> action == EditorInfo.IME_ACTION_DONE
                && editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        editor.show();
    }

    private void setFilter(StreamFilter next) {
        if (!current()) return;
        filter = next;
        filterPreferences.edit().putString(filterScope + "resolution", next.resolution.name())
                .putString(filterScope + "include", next.includedText)
                .putString(filterScope + "exclude", next.excludedText).apply();
        if (!loading && !sources.isEmpty()) renderSources();
    }

    private void openSource(Tmdb.Title card) {
        if (!current()) { finish(); return; }
        int index = card.id - 1;
        if (index < 0 || index >= sources.size() || videoId == null) return;
        StremioStreams.Source source = sources.get(index);
        if (!source.needsStremio) {
            NoiroPlayerActivity.open(this, source, type, videoId, title, sources, playbackScope);
        } else if (!BuildConfig.PLAY_DISTRIBUTION && StreamPolicy.web(source.externalUrl, true)) {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(source.externalUrl))); }
            catch (Exception missing) { Toast.makeText(this, "No app can open this source.", Toast.LENGTH_LONG).show(); }
        } else openStremio();
    }

    private void openStremio() {
        if (!current() || videoId == null) return;
        try {
            String imdb = videoId.split(":")[0];
            String link = "stremio:///detail/" + type + "/" + imdb + "/" + videoId;
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage("com.stremio.one"));
        } catch (Exception missing) { Toast.makeText(this, "Install Stremio to open this source type.", Toast.LENGTH_LONG).show(); }
    }

    @Override protected void onResume() {
        super.onResume();
        if (results == null) return;
        if (!current()) { finish(); return; }
        results.resume();
    }

    @Override protected void onPause() {
        if (results != null) results.pause();
        super.onPause();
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

    @Override protected void onDestroy() {
        generation++;
        if (worker != null) worker.interrupt();
        if (artworkWorker != null) artworkWorker.interrupt();
        if (filterWorker != null) filterWorker.interrupt();
        if (results != null) results.destroy();
        super.onDestroy();
    }
}
