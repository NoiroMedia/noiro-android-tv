package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public final class KidsActivity extends Activity {
    private static final int MAX_SOURCES = 8;
    private KidsProfileStore store;
    private LinearLayout content;
    private float scale;
    private Thread sourceWorker;
    private int requestGeneration;
    private boolean foreground;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!AppIdentity.appFirst(this)) { finish(); return; }
        Ui.init(this);
        scale = TvUi.k(this);
        store = new KidsProfileStore(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(TvUi.BG);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int side = Math.round(220 * scale), vertical = Math.round(52 * scale);
        content.setPadding(side, vertical, side, vertical);
        scroll.addView(content);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        if (store == null) return;
        foreground = true;
        render();
    }

    @Override protected void onPause() {
        foreground = false;
        requestGeneration++;
        if (sourceWorker != null) { sourceWorker.interrupt(); sourceWorker = null; }
        super.onPause();
    }

    @Override public void onBackPressed() {
        if (store != null && store.active()) leave();
        else super.onBackPressed();
    }

    private void render() {
        content.removeAllViews();
        boolean active = store.active();
        TextView heading = TvUi.text(this, scale, 52, Ui.displaySemibold, TvUi.INK);
        heading.setText(s(active ? R.string.kids_title : R.string.kids_manage));
        content.addView(heading);
        if (active) showKids();
        else showManagement();
    }

    private void showKids() {
        List<KidsProfilePolicy.Entry> titles = store.approved();
        if (titles.isEmpty()) line(store.configured() ? R.string.kids_empty : R.string.kids_storage_unavailable);
        TextView first = null;
        for (KidsProfilePolicy.Entry entry : titles) {
            TextView title = button(entry.name, () -> play(entry));
            if (first == null) first = title;
        }
        TextView exit = button(R.string.kids_leave, this::leave);
        (first == null ? exit : first).requestFocus();
    }

    private void showManagement() {
        line(R.string.kids_manage_help);
        if (!store.configured()) {
            button(R.string.kids_set_pin, () -> pin(R.string.kids_set_pin, R.string.kids_pin_rule,
                    KidsPinDialog.Mode.CREATE, (pin, unused) -> store.createPin(pin), this::render)).requestFocus();
            button(R.string.kids_back, this::finish);
            return;
        }
        button(R.string.kids_enter, this::enter).requestFocus();
        button(R.string.kids_change_pin, () -> pin(R.string.kids_change_pin, R.string.kids_pin_rule,
                KidsPinDialog.Mode.CHANGE, store::changePin, this::render));
        line(R.string.kids_approve_help);
        for (KidsProfilePolicy.Entry entry : store.approved()) button(entry.name, () -> remove(entry));
        button(R.string.kids_remove_profile, this::removeProfile);
        button(R.string.kids_back, this::finish);
    }

    private void enter() {
        if (store.active()) { render(); return; }
        KidsProfileStore.Result result = store.enter();
        if (result == KidsProfileStore.Result.OK) KidsMode.restartHome(this);
        else Toast.makeText(this, KidsPinDialog.resultMessage(this, store, result), Toast.LENGTH_LONG).show();
    }

    private void leave() {
        if (!store.active()) { finish(); return; }
        pin(R.string.kids_leave, R.string.kids_leave_help, KidsPinDialog.Mode.ENTER,
                (pin, unused) -> store.leave(pin), () -> KidsMode.restartHome(this));
    }

    private void remove(KidsProfilePolicy.Entry entry) {
        KidsPinDialog.show(this, R.string.kids_remove_title, entry.name, KidsPinDialog.Mode.ENTER, store,
                (pin, unused) -> store.remove(pin, entry.type, entry.videoId), this::render);
    }

    private void removeProfile() {
        pin(R.string.kids_remove_profile, R.string.kids_remove_confirm, KidsPinDialog.Mode.ENTER,
                (pin, unused) -> store.removeProfile(pin), this::render);
    }

    private void pin(int title, int message, KidsPinDialog.Mode mode, KidsPinDialog.Submit work, Runnable success) {
        KidsPinDialog.show(this, title, s(message), mode, store, work, success);
    }

    private void play(KidsProfilePolicy.Entry entry) {
        if (sourceWorker != null || !store.permitsWhileActive(entry.type, entry.videoId)) return;
        AccountState owner = NoiroAccount.current();
        if (!owner.signedIn()) { notice(R.string.kids_requires_stremio); return; }
        int expected = ++requestGeneration;
        AlertDialog progress = new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(entry.name).setMessage(s(R.string.kids_loading))
                .setNegativeButton(android.R.string.cancel, null).create();
        progress.setOnCancelListener(ignored -> cancelSources(expected));
        progress.show();
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(ignored -> {
            cancelSources(expected);
            progress.dismiss();
        });
        sourceWorker = new Thread(() -> {
            List<StremioStreams.Source> direct = new ArrayList<>();
            try {
                for (StremioStreams.Source source : StremioStreams.load(owner, entry.type, entry.videoId).sources) {
                    if (source.needsStremio || !StreamPolicy.web(source.url, true)) continue;
                    direct.add(source);
                    if (direct.size() == MAX_SOURCES) break;
                }
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } catch (Exception unavailable) {
                // Use the same generic failure for an unavailable add-on and an unavailable stream.
            }
            runOnUiThread(() -> {
                progress.dismiss();
                if (expected != requestGeneration) return;
                sourceWorker = null;
                if (!canPlay(entry, owner)) return;
                if (direct.isEmpty()) notice(R.string.kids_no_sources);
                else if (direct.size() == 1) openPlayback(entry, owner, direct.get(0));
                else chooseSource(entry, owner, direct);
            });
        }, "noiro-kids-sources");
        sourceWorker.start();
    }

    private void cancelSources(int expected) {
        if (expected != requestGeneration) return;
        requestGeneration++;
        if (sourceWorker != null) { sourceWorker.interrupt(); sourceWorker = null; }
    }

    private boolean canPlay(KidsProfilePolicy.Entry entry, AccountState owner) {
        return foreground && !isFinishing() && !isDestroyed()
                && store.permitsWhileActive(entry.type, entry.videoId) && NoiroAccount.current().owns(owner.authKey, owner.uid);
    }

    private void chooseSource(KidsProfilePolicy.Entry entry, AccountState owner, List<StremioStreams.Source> direct) {
        String[] names = new String[direct.size()];
        for (int i = 0; i < names.length; i++)
            names[i] = String.format(Ui.locale(), s(R.string.kids_source_number), i + 1);
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog).setTitle(entry.name)
                .setItems(names, (dialog, index) -> {
                    if (canPlay(entry, owner)) openPlayback(entry, owner, direct.get(index));
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void openPlayback(KidsProfilePolicy.Entry entry, AccountState owner, StremioStreams.Source source) {
        if (!KidsPlaybackActivity.open(this, entry, owner, source)) notice(R.string.kids_no_sources);
    }

    private void notice(int message) {
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog).setMessage(s(message))
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private String s(int id) { return KidsPinDialog.text(this, id); }

    private void line(int id) {
        TextView label = TvUi.text(this, scale, 24, Ui.regular, TvUi.DIM);
        label.setText(s(id));
        label.setPadding(0, Math.round(15 * scale), 0, Math.round(11 * scale));
        content.addView(label);
    }

    private TextView button(int label, Runnable action) { return button(s(label), action); }

    private TextView button(String label, Runnable action) {
        TextView button = TvUi.button(this, scale, label, view -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = Math.round(10 * scale);
        content.addView(button, params);
        return button;
    }

    static void manage(Activity from) {
        from.startActivity(new Intent(from, KidsActivity.class));
    }
}
