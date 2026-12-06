package tv.noiro.launcher;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Plays a single approved direct source with no account, provider or external app controls. */
@UnstableApi
public final class KidsPlaybackActivity extends Activity {
    private static final String TICKET = "kids_playback_ticket";
    private static final long TICKET_MS = 10_000L;
    private static final long SEEK_MS = 10_000L;
    private static final AtomicReference<Request> pending = new AtomicReference<>();

    private static final class Request {
        final KidsProfilePolicy.Entry entry;
        final AccountState owner;
        final String url;
        final Map<String, String> headers;
        final String ticket = UUID.randomUUID().toString();
        final long expires = SystemClock.elapsedRealtime() + TICKET_MS;

        Request(KidsProfilePolicy.Entry entry, AccountState owner, StremioStreams.Source source) {
            this.entry = entry;
            this.owner = owner;
            url = source.url;
            headers = new LinkedHashMap<>(source.headers);
        }
    }

    static boolean open(Activity activity, KidsProfilePolicy.Entry entry, AccountState owner, StremioStreams.Source source) {
        if (!AppIdentity.appFirst(activity) || entry == null || owner == null || source == null || source.needsStremio
                || !StreamPolicy.web(source.url, true)) return false;
        Request request = new Request(entry, owner, source);
        for (Map.Entry<String, String> header : request.headers.entrySet()) {
            if (!PlaybackPolicy.allowedHeader(header.getKey(), header.getValue())) return false;
        }
        if (!allowed(new KidsProfileStore(activity), request)) return false;
        Request previous = pending.get();
        if (previous != null && previous.expires > SystemClock.elapsedRealtime()) return false;
        if (!pending.compareAndSet(previous, request)) return false;
        try {
            activity.startActivity(new Intent(activity, KidsPlaybackActivity.class).putExtra(TICKET, request.ticket));
            new Handler(Looper.getMainLooper()).postDelayed(() -> pending.compareAndSet(request, null), TICKET_MS);
            return true;
        } catch (RuntimeException unavailable) {
            pending.compareAndSet(request, null);
            return false;
        }
    }

    private static boolean allowed(KidsProfileStore store, Request request) {
        return request != null && NoiroAccount.current().owns(request.owner.authKey, request.owner.uid)
                && store.permitsWhileActive(request.entry.type, request.entry.videoId);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private KidsProfileStore store;
    private Request request;
    private PlayerView video;
    private TextView status, rewind, playButton, forward, back;
    private ExoPlayer player;
    private volatile boolean foreground;
    private long position;
    private boolean playWhenReady = true;
    private boolean failed;
    private final Runnable watchAccess = new Runnable() {
        @Override public void run() {
            if (!foreground) return;
            if (!allowed(store, request)) {
                release();
                finish();
                return;
            }
            main.postDelayed(this, 1000L);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new KidsProfileStore(this);
        String ticket = getIntent().getStringExtra(TICKET);
        getIntent().removeExtra(TICKET);
        Request candidate = pending.get();
        if (!AppIdentity.appFirst(this) || candidate == null || !candidate.ticket.equals(ticket)
                || !pending.compareAndSet(candidate, null) || candidate.expires <= SystemClock.elapsedRealtime()
                || !allowed(store, candidate)) {
            finish();
            return;
        }
        request = candidate;
        Ui.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        makeView();
    }

    private void makeView() {
        float scale = TvUi.k(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        video = new PlayerView(this);
        video.setUseController(false);
        video.setFocusable(false);
        video.setDescendantFocusability(FrameLayout.FOCUS_BLOCK_DESCENDANTS);
        video.setSaveEnabled(false);
        root.addView(video, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setPadding(Math.round(48 * scale), Math.round(18 * scale), Math.round(48 * scale), Math.round(22 * scale));
        panel.setBackgroundColor(0xD90B0D12);
        status = TvUi.text(this, scale, 25, Ui.regular, TvUi.INK);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText(text(R.string.kids_playback_loading));
        panel.addView(status, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER);
        actions.setPadding(0, Math.round(14 * scale), 0, 0);
        rewind = button(actions, scale, R.string.kids_playback_rewind, () -> seek(-SEEK_MS));
        playButton = button(actions, scale, R.string.kids_playback_pause, () -> toggle());
        forward = button(actions, scale, R.string.kids_playback_forward, () -> seek(SEEK_MS));
        back = button(actions, scale, R.string.kids_playback_back, this::finish);
        panel.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        root.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        setContentView(root);
        updateControls();
        back.requestFocus();
    }

    private TextView button(LinearLayout row, float scale, int label, Runnable action) {
        TextView view = TvUi.button(this, scale, text(label), ignored -> action.run());
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, -2);
        size.leftMargin = Math.round(12 * scale);
        size.rightMargin = Math.round(12 * scale);
        row.addView(view, size);
        return view;
    }

    @Override protected void onResume() {
        super.onResume();
        if (isFinishing() || !allowed(store, request)) { finish(); return; }
        foreground = true;
        if (!failed) {
            try { startPlayer(); }
            catch (RuntimeException unavailable) { playbackUnavailable(); }
        }
        main.post(watchAccess);
    }

    private void startPlayer() {
        androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF);
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent("Noiro Android TV")
                .setConnectTimeoutMs(10_000).setReadTimeoutMs(15_000)
                .setAllowCrossProtocolRedirects(false)
                .setDefaultRequestProperties(request.headers);
        Request expected = request;
        DataSource.Factory transport = () -> new HttpsSource(http.createDataSource(),
                () -> foreground && allowed(store, expected));
        ExoPlayer configured = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this).setDataSourceFactory(transport))
                .build();
        player = configured;
        configured.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
        configured.setHandleAudioBecomingNoisy(true);
        configured.addListener(new Player.Listener() {
            @Override public void onEvents(Player changed, Player.Events events) {
                if (player == changed) updateControls();
            }
            @Override public void onPlayerError(PlaybackException unavailable) {
                if (player == configured) playbackUnavailable();
            }
        });
        video.setPlayer(configured);
        configured.setMediaItem(MediaItem.fromUri(expected.url), position);
        configured.setPlayWhenReady(playWhenReady);
        configured.prepare();
        updateControls();
        playButton.requestFocus();
    }

    private void playbackUnavailable() {
        failed = true;
        release();
        status.setText(text(R.string.kids_playback_unavailable));
        status.setVisibility(View.VISIBLE);
        back.requestFocus();
    }

    private void updateControls() {
        if (playButton == null) return;
        boolean ready = player != null;
        boolean seekable = ready && player.isCurrentMediaItemSeekable();
        rewind.setEnabled(seekable);
        forward.setEnabled(seekable);
        playButton.setEnabled(ready);
        playButton.setText(text(!ready || player.getPlayWhenReady() ? R.string.kids_playback_pause : R.string.kids_playback_play));
        if (ready) {
            int state = player.getPlaybackState();
            int message = state == Player.STATE_ENDED ? R.string.kids_playback_ended : R.string.kids_playback_loading;
            status.setText(text(message));
            status.setVisibility(state == Player.STATE_READY ? View.GONE : View.VISIBLE);
        }
    }

    private void seek(long delta) {
        if (!foreground || !allowed(store, request)) { finish(); return; }
        if (player != null && player.isCurrentMediaItemSeekable()) {
            player.seekTo(PlaybackPolicy.seek(player.getCurrentPosition(), delta, player.getDuration()));
        }
    }

    private void toggle() {
        if (!foreground || !allowed(store, request)) { finish(); return; }
        if (player == null) return;
        if (player.getPlaybackState() == Player.STATE_ENDED) {
            player.seekTo(0);
            player.play();
        } else if (player.getPlayWhenReady()) player.pause();
        else player.play();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (event.getAction() == KeyEvent.ACTION_UP) toggle();
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (event.getAction() == KeyEvent.ACTION_UP)
                    seek(event.getKeyCode() == KeyEvent.KEYCODE_MEDIA_REWIND ? -SEEK_MS : SEEK_MS);
                return true;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                if (event.getAction() == KeyEvent.ACTION_UP) finish();
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                return true;
            default:
                return super.dispatchKeyEvent(event);
        }
    }

    @Override public void onBackPressed() { finish(); }

    @Override protected void onPause() {
        foreground = false;
        main.removeCallbacks(watchAccess);
        release();
        super.onPause();
    }

    @Override protected void onDestroy() {
        foreground = false;
        main.removeCallbacks(watchAccess);
        release();
        request = null;
        super.onDestroy();
    }

    private void release() {
        ExoPlayer old = player;
        if (old == null) return;
        player = null;
        position = Math.max(0L, old.getCurrentPosition());
        playWhenReady = old.getPlayWhenReady();
        video.setPlayer(null);
        old.release();
        updateControls();
    }

    private String text(int resource) { return Ui.string(this, resource); }

    /** Applies the same HTTPS policy to every Media3 request, including adaptive-stream children. */
    private static final class HttpsSource implements DataSource {
        private final DataSource delegate;
        private final BooleanSupplier permitted;

        HttpsSource(DataSource delegate, BooleanSupplier permitted) {
            this.delegate = delegate;
            this.permitted = permitted;
        }

        @Override public long open(DataSpec spec) throws IOException {
            if (!permitted.getAsBoolean() || !https(spec.uri)) throw new IOException("kids_source_unavailable");
            long length = delegate.open(spec);
            if (!https(delegate.getUri())) {
                delegate.close();
                throw new IOException("kids_source_unavailable");
            }
            return length;
        }

        private static boolean https(Uri uri) { return uri != null && StreamPolicy.web(uri.toString(), true); }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException { return delegate.read(buffer, offset, length); }
        @Override public Uri getUri() { return delegate.getUri(); }
        @Override public Map<String, java.util.List<String>> getResponseHeaders() { return delegate.getResponseHeaders(); }
        @Override public void addTransferListener(TransferListener listener) { delegate.addTransferListener(listener); }
        @Override public void close() throws IOException { delegate.close(); }
    }
}
