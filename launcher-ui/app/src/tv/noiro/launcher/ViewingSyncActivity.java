package tv.noiro.launcher;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Map;

/** TV controls for the existing Stremio session and optional Noiro viewing sync. */
public class ViewingSyncActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean active;
    private volatile int generation;
    private Thread worker;
    private AccountState displayedOwner = AccountState.EMPTY;
    private ViewingSync.Report lastResult;
    private boolean checking;
    private LinearLayout content;
    private TextView account, scope, description, result, details, sync, check, stremio, cloud;
    private float k;

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (!active) return;
            showStatus();
            main.postDelayed(this, 1000L);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (KidsMode.blockAdultScreen(this)) return;
        if (!AppIdentity.standalone(this)) { finish(); return; }
        Ui.init(this);
        NoiroAccount.init(this);
        WatchProgress.init(this);
        k = TvUi.k(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(TvUi.BG);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(px(340), px(80), px(340), px(80));
        scroll.addView(content);
        setContentView(scroll);

        line(text(R.string.viewing_sync_title), 52, TvUi.INK);
        account = line("", 28, TvUi.DIM);
        scope = line("", 34, TvUi.INK);
        description = line("", 26, TvUi.DIM);
        result = line("", 27, TvUi.INK);
        result.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        details = line("", 23, TvUi.DIM);
        sync = button(R.string.viewing_sync_now, () -> runSync(false));
        check = button(R.string.viewing_sync_check, () -> runSync(true));
        stremio = button(R.string.viewing_sync_stremio_connect, () -> openAccount(false));
        cloud = button(R.string.viewing_sync_manage_cloud, () -> openAccount(true));
        button(R.string.native_account_back, this::finish);
    }

    @Override protected void onResume() {
        super.onResume();
        if (content == null) return;
        active = true;
        showStatus();
        if (ViewingSync.signedIn(NoiroAccount.current())) {
            SupporterChecks.start(false, () -> { if (active) showStatus(); });
        }
        main.postDelayed(watch, 1000L);
    }

    @Override protected void onPause() {
        active = false;
        cancelSync();
        main.removeCallbacksAndMessages(null);
        super.onPause();
    }

    private void cancelSync() {
        generation++;
        if (worker != null) worker.interrupt();
        worker = null;
    }

    private void openAccount(boolean showCloud) {
        startActivity(new Intent(this, OnboardingActivity.class)
                .putExtra("manage", true).putExtra("cloud_info", showCloud));
    }

    private void showStatus() {
        AccountState owner = NoiroAccount.current();
        boolean signedIn = ViewingSync.signedIn(owner);
        if (owner != displayedOwner && !owner.owns(displayedOwner.authKey, displayedOwner.uid)) {
            cancelSync();
            lastResult = null;
        }
        displayedOwner = owner;
        boolean connected = signedIn && NoiroAccount.ready();
        boolean syncing = worker != null;

        String label = owner.label.trim().replace('\n', ' ').replace('\r', ' ');
        if (label.length() > 120) label = label.substring(0, 120);
        showText(account, !signedIn ? text(R.string.viewing_sync_stremio_disconnected)
                : label.isEmpty() ? text(R.string.viewing_sync_stremio_connected)
                : String.format(text(R.string.viewing_sync_stremio_identity), label));
        showText(scope, text(!signedIn ? R.string.viewing_sync_connect_status
                : connected ? R.string.viewing_sync_cloud_status : R.string.viewing_sync_local_status));
        showText(description, text(!signedIn ? R.string.viewing_sync_connect_info
                : connected ? R.string.viewing_sync_cloud_info : R.string.viewing_sync_local_info));
        showText(result, message());
        result.setVisibility(result.length() > 0 ? View.VISIBLE : View.GONE);
        showText(details, diagnostics());
        details.setVisibility(details.length() > 0 ? View.VISIBLE : View.GONE);
        sync.setVisibility(connected || syncing ? View.VISIBLE : View.GONE);
        check.setVisibility(connected || syncing ? View.VISIBLE : View.GONE);
        sync.setEnabled(!syncing);
        check.setEnabled(!syncing);
        showText(sync, text(syncing && !checking ? R.string.viewing_sync_working : R.string.viewing_sync_now));
        showText(check, text(syncing && checking ? R.string.viewing_sync_checking : R.string.viewing_sync_check));
        showText(stremio, text(signedIn ? R.string.viewing_sync_stremio_manage : R.string.viewing_sync_stremio_connect));
        cloud.setVisibility(signedIn ? View.VISIBLE : View.GONE);
        if (getCurrentFocus() == null) (connected ? sync : stremio).requestFocus();
    }

    private String message() {
        if (lastResult == null) return "";
        switch (lastResult.result) {
            case REFRESHED:
                return NoiroAccount.ready() ? text(lastResult.readOnly
                        ? R.string.viewing_sync_checked : R.string.viewing_sync_success) : "";
            case PARTIAL:
                return text(lastResult.readOnly ? R.string.viewing_sync_checked : R.string.viewing_sync_partial);
            case UNAVAILABLE:
                return text(lastResult.readOnly ? R.string.viewing_sync_check_unavailable : R.string.viewing_sync_unavailable);
            default: return "";
        }
    }

    private String diagnostics() {
        if (lastResult == null || lastResult.result == ViewingSync.Result.CANCELLED) return "";
        StringBuilder lines = new StringBuilder();
        for (Map.Entry<ViewingSync.Source, ViewingSync.Status> source : lastResult.sources.entrySet()) {
            if (lines.length() > 0) lines.append('\n');
            lines.append(source.getKey().label).append(" · ").append(sourceStatus(source.getValue()));
        }
        if (lastResult.pending >= 0) {
            if (lines.length() > 0) lines.append('\n');
            lines.append(String.format(text(R.string.viewing_sync_pending_count), lastResult.pending));
        }
        if (lastResult.uploadUnconfirmed) {
            if (lines.length() > 0) lines.append('\n');
            lines.append(text(R.string.viewing_sync_upload_unconfirmed));
        }
        return lines.toString();
    }

    private String sourceStatus(ViewingSync.Status status) {
        switch (status) {
            case AVAILABLE: return text(R.string.viewing_sync_source_available);
            case NOT_CONNECTED: return text(R.string.viewing_sync_source_not_connected);
            case DISABLED: return text(R.string.viewing_sync_source_disabled);
            case RECONNECT: return text(R.string.viewing_sync_source_reconnect);
            case UNAVAILABLE: return text(R.string.viewing_sync_source_unavailable);
            default: return text(R.string.viewing_sync_source_unknown);
        }
    }

    private void runSync(boolean readOnly) {
        AccountState owner = NoiroAccount.current();
        if (!active || worker != null || !ViewingSync.signedIn(owner) || !NoiroAccount.ready()) return;
        int run = ++generation;
        checking = readOnly;
        lastResult = null;
        Thread task = new Thread(() -> {
            ViewingSync.Report outcome = readOnly
                    ? ViewingSync.check(owner, () -> active && generation == run)
                    : ViewingSync.now(owner, () -> active && generation == run);
            main.post(() -> {
                if (!active || generation != run || isFinishing() || isDestroyed()) return;
                worker = null;
                if (NoiroAccount.current().owns(owner.authKey, owner.uid)) lastResult = outcome;
                showStatus();
            });
        }, "noiro-viewing-sync");
        worker = task;
        showStatus();
        if (worker == task) task.start();
    }

    private String text(int resource) { return Ui.string(this, resource); }
    private int px(int value) { return Math.round(value * k); }

    private static void showText(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private TextView line(String value, int size, int color) {
        TextView view = TvUi.text(this, k, size, size >= 40 ? Ui.displaySemibold : Ui.regular, color);
        view.setText(value);
        view.setPadding(0, px(12), 0, px(12));
        content.addView(view);
        return view;
    }

    private TextView button(int resource, Runnable action) {
        TextView view = TvUi.button(this, k, text(resource), ignored -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = px(16);
        content.addView(view, params);
        return view;
    }
}
