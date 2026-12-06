package tv.noiro.launcher;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.ui.PlayerView;
import java.net.URI;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Plex PIN, personal libraries and direct play from this TV. */
@UnstableApi
public final class PlexLibraryActivity extends Activity {
    private static final Runnable NO_ACTION = () -> {};
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private PrivatePlexVault vault;
    private PrivatePlex plex;
    private ScrollView scroll;
    private LinearLayout body;
    private TextView firstButton;
    private Future<?> pending;
    private int generation;
    private float scale;
    private Runnable back = NO_ACTION;
    private boolean linking, reopenOnResume;
    private Playback playback;
    private ExoPlayer player;
    private PlayerView playerView;

    private interface Request<T> { T execute() throws Exception; }

    private static final class Playback {
        final PrivatePlex.Server server;
        final PrivatePlex.Entry item;
        final List<URI> origins;
        final Consumer<URI> reopen;
        URI returnOrigin;
        int nextOrigin;
        long position;
        boolean playWhenReady = true;
        TrackSelectionParameters tracks;
        PlaybackParameters parameters;

        Playback(PrivatePlex.Server server, URI primary, PrivatePlex.Entry item, Consumer<URI> reopen) {
            this.server = server;
            this.item = item;
            this.reopen = reopen;
            returnOrigin = primary;
            origins = server.playbackOrigins(primary);
        }

        void returnToTitles() { reopen.accept(returnOrigin); }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (KidsMode.blockAdultScreen(this)) return;
        Ui.init(this);
        scale = TvUi.k(this);
        vault = new PrivatePlexVault(this);
        try {
            plex = new PrivatePlex(vault.clientId());
            open();
        } catch (Exception unavailable) {
            failure("Plex", "This TV could not initialize Plex.", this::finish);
        }
    }

    @Override protected void onPause() {
        if (linking) {
            cancel();
            linking = false;
            reopenOnResume = true;
        }
        if (playback != null) playback.playWhenReady = false;
        if (player != null) player.pause();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (KidsMode.blockAdultScreen(this)) return;
        if (reopenOnResume) {
            reopenOnResume = false;
            open();
        }
    }

    @Override protected void onDestroy() {
        playback = null;
        cancel();
        releasePlayer();
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        Runnable action = playback == null ? back : playback::returnToTitles;
        playback = null;
        cancel();
        releasePlayer();
        if (action != null) action.run();
    }

    private void cancel() {
        generation++;
        if (pending != null) pending.cancel(true);
        pending = null;
    }

    private void releasePlayer() {
        ExoPlayer old = player;
        player = null;
        if (playerView != null) playerView.setPlayer(null);
        playerView = null;
        if (old != null) old.release();
    }

    private void page(String title, Runnable previous) {
        releasePlayer();
        back = previous;
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(TvUi.BG);
        scroll.setFillViewport(true);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(px(110), px(65), px(110), px(55));
        scroll.addView(body);
        setContentView(scroll);
        firstButton = null;
        TextView heading = TvUi.text(this, scale, 50, Ui.displaySemibold, TvUi.INK);
        heading.setText(title);
        body.addView(heading);
    }

    private int px(int design) { return Math.round(design * scale); }

    private void text(String message) {
        TextView view = TvUi.text(this, scale, 27, Ui.regular, TvUi.DIM);
        view.setText(message);
        view.setPadding(0, px(14), 0, px(14));
        body.addView(view);
    }

    private void button(String label, Runnable action) {
        TextView view = TvUi.button(this, scale, label, v -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = px(10);
        body.addView(view, params);
        if (firstButton == null) {
            firstButton = view;
            firstButton.requestFocus();
        }
    }

    private void failure(String title, String message, Runnable previous) {
        page(title, previous);
        text(message);
        button("Back", previous);
    }

    private <T> void request(Request<T> request, Consumer<T> received, Consumer<Exception> failed) {
        cancel();
        final int run = generation;
        pending = worker.submit(() -> {
            try {
                T value = request.execute();
                runOnUiThread(() -> {
                    if (generation == run && !isDestroyed()) received.accept(value);
                });
            } catch (Exception unavailable) {
                runOnUiThread(() -> {
                    if (generation == run && !isDestroyed()) failed.accept(unavailable);
                });
            }
        });
    }

    private void open() {
        linking = false;
        String token = vault.load();
        if (token.isEmpty()) {
            page("Plex", this::finish);
            text("Connect Plex to watch video from the private servers and libraries shared with your Plex account.");
            button("Connect Plex", this::startLink);
            button("Back", this::finish);
            return;
        }
        Runnable disconnect = () -> {
            cancel();
            try {
                vault.clear();
                open();
            } catch (Exception unavailable) {
                failure("Plex", "This TV could not clear the Plex session.", this::finish);
            }
        };
        page("Plex", this::finish);
        text("Loading Plex servers…");
        request(() -> plex.servers(token), servers -> {
            page("Plex servers", this::finish);
            if (servers.entries.isEmpty()) {
                text(getString(R.string.plex_direct_signed_in));
                text(noServers(servers));
                if (NoiroAccount.ready()) {
                    text(getString(R.string.plex_direct_cloud_explanation));
                    button(getString(R.string.plex_direct_open_catalogs),
                            () -> startActivity(new Intent(this, PlexRowsActivity.class)));
                }
            }
            for (PrivatePlex.Server server : servers.entries) button(server.name, () -> openServer(server));
            button("Refresh servers", this::open);
            button("Disconnect Plex from this TV", disconnect);
            button("Back", this::finish);
        }, unavailable -> {
            page("Plex", this::finish);
            text(unavailable instanceof PrivatePlex.Failure
                    && ((PrivatePlex.Failure) unavailable).status == 401
                    ? "The Plex session expired. Disconnect it and connect again."
                    : "Plex servers could not be loaded. Check your connection and try again.");
            button("Retry", this::open);
            button("Disconnect Plex from this TV", disconnect);
            button("Back", this::finish);
        });
    }

    private static String noServers(PrivatePlex.Servers servers) {
        if (servers.advertised == 0) return "Plex did not report any private media servers for this account.";
        if (servers.withAuthorization == 0) return "Plex reported servers, but did not authorize access to their libraries.";
        if (servers.withHttps == 0) return "Plex reported servers, but none advertised an HTTPS connection.";
        return "Plex did not provide a server with both HTTPS and a usable authorization.";
    }

    private void startLink() {
        linking = true;
        page("Connect Plex", this::open);
        text("Requesting a Plex sign-in code…");
        request(plex::begin, this::showPin, unavailable ->
                failure("Connect Plex", "Plex sign-in is unavailable right now.", this::open));
    }

    private void showPin(PrivatePlex.Pin pin) {
        page("Connect Plex", this::open);
        text("Scan the QR code with your phone and approve Noiro in Plex.");
        ImageView view = new ImageView(this);
        view.setContentDescription("Plex sign-in QR code");
        try {
            view.setImageBitmap(OnboardingActivity.render(Qr.encode(pin.approvalUrl), px(310)));
        } catch (IllegalArgumentException invalid) {
            linking = false;
            failure("Connect Plex", "Plex returned an unsupported sign-in code.", this::open);
            return;
        }
        body.addView(view, new LinearLayout.LayoutParams(px(310), px(310)));
        button("Cancel", () -> { cancel(); open(); });
        request(() -> {
            long expires = SystemClock.elapsedRealtime() + 300_000;
            while (SystemClock.elapsedRealtime() < expires) {
                String token = plex.poll(pin);
                if (token != null) return token;
                Thread.sleep(1500);
            }
            throw new java.io.IOException("Plex code expired");
        }, token -> {
            try {
                vault.save(token);
                open();
            } catch (Exception unavailable) {
                failure("Connect Plex", "This TV could not save the Plex session.", this::open);
            }
        }, unavailable -> {
            linking = false;
            failure("Connect Plex", "The Plex sign-in did not complete. Get a new code to try again.", this::open);
        });
    }

    private void openServer(PrivatePlex.Server server) {
        page(server.name, this::open);
        text("Loading libraries…");
        connect(server, 0);
    }

    private void connect(PrivatePlex.Server server, int position) {
        if (position >= server.origins.size()) {
            failure(server.name, "No secure connection to this server is reachable.", this::open);
            return;
        }
        URI origin = server.origins.get(position);
        request(() -> plex.sections(server, origin), sections -> {
            page(server.name, this::open);
            if (sections.isEmpty()) text("This Plex account has no movie or TV libraries on this server.");
            for (PrivatePlex.Entry section : sections) {
                button(section.title, () -> openPage(server, origin, section, 0, () -> openServer(server)));
            }
            button("Back", this::open);
        }, unavailable -> connect(server, position + 1));
    }

    private void openPage(PrivatePlex.Server server, URI origin, PrivatePlex.Entry parent,
                          int index, Runnable previous) {
        page(parent.title, previous);
        text("Loading titles…");
        Runnable reopen = () -> openPage(server, origin, parent, index, previous);
        request(() -> plex.page(server, origin, parent, index), items -> {
            page(parent.title, previous);
            if (items.isEmpty()) text("No video titles on this page.");
            for (PrivatePlex.Entry item : items) {
                button(item.title, () -> {
                    if (item.playable()) play(server, origin, item,
                            connected -> openPage(server, connected, parent, index, previous));
                    else openPage(server, origin, item, 0, reopen);
                });
            }
            if (index > 0) button("Previous page",
                    () -> openPage(server, origin, parent, index - PrivatePlex.PAGE_SIZE, previous));
            if (items.size() >= PrivatePlex.PAGE_SIZE) button("Next page",
                    () -> openPage(server, origin, parent, index + PrivatePlex.PAGE_SIZE, previous));
            button("Back", previous);
        }, unavailable -> failure(parent.title, "Plex titles could not be loaded.", previous));
    }

    private void play(PrivatePlex.Server server, URI origin, PrivatePlex.Entry item, Consumer<URI> reopen) {
        playback = new Playback(server, origin, item, reopen);
        tryPlayback(playback);
    }

    private void tryPlayback(Playback expected) {
        if (playback != expected || isFinishing() || isDestroyed()) return;
        if (expected.nextOrigin >= expected.origins.size()) {
            playbackFailure(expected, "No secure Plex connection could play this video.");
            return;
        }
        URI origin = expected.origins.get(expected.nextOrigin++);
        page(expected.item.title, expected::returnToTitles);
        text(expected.nextOrigin == 1 ? "Opening Plex video…" : "Reconnecting to Plex…");
        button("Back", this::onBackPressed);
        request(() -> plex.stream(expected.server, origin, expected.item),
                stream -> startPlayback(expected, stream), unavailable -> tryPlayback(expected));
    }

    private void startPlayback(Playback expected, PrivatePlex.Stream stream) {
        if (playback != expected || isFinishing() || isDestroyed()) return;
        expected.returnOrigin = stream.origin;
        ExoPlayer configured = new ExoPlayer.Builder(this).build();
        player = configured;
        playerView = new PlayerView(this);
        setContentView(playerView);
        playerView.setPlayer(configured);
        MediaItem media = MediaItem.fromUri(stream.origin.resolve(stream.path).toASCIIString());
        configured.setMediaSource(new ProgressiveMediaSource.Factory(() -> new PrivatePlexDataSource(stream))
                .createMediaSource(media), expected.position);
        if (expected.tracks != null) configured.setTrackSelectionParameters(expected.tracks);
        if (expected.parameters != null) configured.setPlaybackParameters(expected.parameters);
        configured.addListener(new Player.Listener() {
            private boolean ready;

            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) ready = true;
            }

            @Override public void onRenderedFirstFrame() {
                if (BuildConfig.DEBUG) android.util.Log.i("NoiroPlexTest", "first_video_frame");
            }

            @Override public void onPlayerError(PlaybackException error) {
                if (player != configured || playback != expected || isFinishing() || isDestroyed()) return;
                if (BuildConfig.DEBUG) android.util.Log.i("NoiroPlexTest", "playback_error_" + error.errorCode);
                if (!recoverable(error.errorCode)) {
                    playbackFailure(expected, "This Plex video could not play directly on this TV.");
                    return;
                }
                long position = configured.getCurrentPosition();
                // Early failure on a replacement must not discard the last known resume position.
                if (ready || position > 0) expected.position = Math.max(0, position);
                expected.playWhenReady = configured.getPlayWhenReady();
                expected.tracks = configured.getTrackSelectionParameters();
                expected.parameters = configured.getPlaybackParameters();
                tryPlayback(expected);
            }
        });
        playerView.requestFocus();
        configured.setPlayWhenReady(expected.playWhenReady);
        configured.prepare();
    }

    private void playbackFailure(Playback expected, String message) {
        playback = null;
        failure(expected.item.title, message, expected::returnToTitles);
    }

    private static boolean recoverable(int code) {
        switch (code) {
            case PlaybackException.ERROR_CODE_IO_UNSPECIFIED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS:
            case PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND:
                return true;
            default:
                return false;
        }
    }
}
