package tv.noiro.launcher;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Chooses the linked Plex rows that are visible on this TV's Main Home. */
public final class PlexRowsActivity extends Activity {
    private LinearLayout content;
    private float scale;
    private int generation;
    private Thread worker;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (KidsMode.blockAdultScreen(this)) return;
        Ui.init(this);
        scale = TvUi.k(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(TvUi.BG);
        scroll.setVerticalScrollBarEnabled(false);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(px(250), px(56), px(250), px(56));
        scroll.addView(content);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        load();
    }

    @Override protected void onPause() {
        generation++;
        if (worker != null) worker.interrupt();
        worker = null;
        super.onPause();
    }

    private void load() {
        int request = ++generation;
        AccountState owner = NoiroAccount.current();
        String profile = StudioHome.selection(this, owner);
        if (!owner.signedIn()) {
            message(R.string.plex_rows_sign_in, false);
        } else if (!NoiroAccount.ready()) {
            message(R.string.plex_rows_cloud_required, false);
        } else if (!"main".equals(profile)) {
            message(R.string.plex_rows_main_required, false);
        } else {
            message(R.string.plex_rows_loading, false);
            worker = new Thread(() -> {
                try {
                    StudioHome.PlexHome home = StudioHome.plexHome(owner);
                    runOnUiThread(() -> {
                        if (!active(request)) return;
                        if (owns(owner, profile)) showRows(home, owner, profile);
                        else load();
                    });
                } catch (Exception unavailable) {
                    runOnUiThread(() -> {
                        if (!active(request)) return;
                        if (owns(owner, profile)) message(R.string.plex_rows_unavailable, true);
                        else load();
                    });
                }
            }, "noiro-plex-rows");
            worker.start();
        }
    }

    private void showRows(StudioHome.PlexHome home, AccountState owner, String profile) {
        if (!home.connected) {
            message(R.string.plex_rows_unlinked, true);
            return;
        }
        Map<String, StudioHome.Row> choices = new LinkedHashMap<>();
        for (StudioHome.Row row : home.rows)
            if (PlexRowVisibility.validId(row.plexId)) choices.putIfAbsent(row.plexId, row);
        if (choices.isEmpty()) {
            message(R.string.plex_rows_empty, true);
            return;
        }
        header(R.string.plex_rows_help);
        Set<String> hidden = PlexRowVisibility.hidden(this, owner, profile);
        View first = null;
        for (StudioHome.Row row : choices.values()) {
            CheckBox choice = new CheckBox(this);
            choice.setText(row.name);
            choice.setTextColor(TvUi.INK);
            choice.setButtonTintList(ColorStateList.valueOf(TvUi.INK));
            choice.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 28 * scale);
            choice.setGravity(Gravity.CENTER_VERTICAL);
            choice.setMinHeight(px(66));
            choice.setPadding(px(18), 0, px(18), 0);
            choice.setFocusable(true);
            choice.setChecked(!hidden.contains(row.plexId));
            choice.setOnFocusChangeListener((view, focused) ->
                    view.setBackground(focused ? TvUi.round(TvUi.CARD, px(12)) : null));
            choice.setOnClickListener(view -> {
                if (!PlexRowVisibility.setVisible(this, owner, profile, row.plexId, choice.isChecked())) load();
            });
            content.addView(choice, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (first == null) first = choice;
        }
        backButton();
        if (first != null) first.requestFocus();
    }

    private boolean active(int request) {
        return generation == request && !isFinishing() && !isDestroyed();
    }

    private boolean owns(AccountState owner, String profile) {
        return StudioHome.current(owner) && NoiroAccount.ready()
                && profile.equals(StudioHome.selection(this, owner));
    }

    private void message(int label, boolean retry) {
        header(label);
        if (retry) addButton(R.string.plex_rows_retry, view -> load()).requestFocus();
        View back = backButton();
        if (!retry) back.requestFocus();
    }

    private void header(int label) {
        content.removeAllViews();
        TextView title = TvUi.text(this, scale, 52, Ui.displaySemibold, TvUi.INK);
        title.setText(getString(R.string.plex_rows_title));
        content.addView(title);
        TextView help = TvUi.text(this, scale, 27, Ui.regular, TvUi.DIM);
        help.setText(getString(label));
        help.setPadding(0, px(12), 0, px(22));
        content.addView(help);
    }

    private View backButton() {
        return addButton(R.string.plex_rows_back, view -> finish());
    }

    private View addButton(int label, View.OnClickListener click) {
        View button = TvUi.button(this, scale, getString(label), click);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = px(12);
        content.addView(button, params);
        return button;
    }

    private int px(int value) { return Math.round(value * scale); }
}
