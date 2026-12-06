package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Settings > Services: the region's streaming services and the app that opens each one ("Automatic" = the official
 * app when installed, "Off" = left out of Explore and the picks), and whether to show titles from every service.
 */
public class ServicesActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private float k;
    private int generation;
    private LinearLayout list;
    private final List<String[]> apps = new ArrayList<>();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (KidsMode.blockAdultScreen(this)) return;
        Ui.init(this);
        k = TvUi.k(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(TvUi.BG);
        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(false);
        scroll.setVerticalScrollBarEnabled(false);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(Math.round(260 * k), Math.round(70 * k), Math.round(260 * k), Math.round(80 * k));
        scroll.addView(list);
        root.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        for (String[] a : HomeApps.launchable(this)) if (!a[0].equals(getPackageName())) apps.add(a);
        Collections.sort(apps, (a, b) -> a[1].toLowerCase(Locale.ROOT).compareTo(b[1].toLowerCase(Locale.ROOT)));
    }

    @Override protected void onResume() {
        super.onResume();
        build(null);
    }

    @Override protected void onPause() {
        generation++;
        super.onPause();
    }

    private void build(List<Providers.Provider> providers) {
        int request = ++generation;
        View focused = getCurrentFocus();
        Object focusTag = focused == null ? null : focused.getTag();
        list.removeAllViews();
        TextView h = TvUi.text(this, k, 56, Ui.displaySemibold, TvUi.INK);
        String heading = Ui.tr("Serviços", "Services");
        h.setText(Tmdb.hasKey() ? getString(R.string.justwatch_section_title, heading) : heading);
        list.addView(h);
        TextView sub = TvUi.text(this, k, 26, Ui.regular, TvUi.DIM);
        sub.setText(Ui.tr("Escolha qual app abre cada serviço. O Explorar pode filtrar por serviços. As sugestões do Início e os streams do Stremio são independentes.",
                "Pick the app that opens each service. Explore can filter by these services. Home recommendations and Stremio streams work independently."));
        sub.setPadding(0, Math.round(12 * k), 0, Math.round(26 * k));
        list.addView(sub);
        list.addView(row("all", null, Ui.tr("Mostrar todos os serviços", "Show every service"),
                Prefs.showAllProviders() ? Ui.tr("Ligado", "On") : Ui.tr("Desligado", "Off"), v -> {
                    Prefs.setShowAllProviders(!Prefs.showAllProviders());
                    build(providers);
                }));
        if (!Tmdb.hasKey()) {
            TextView help = TvUi.text(this, k, 28, Ui.regular, TvUi.DIM);
            help.setText(Ui.tr("Gerencie sua conexão em noiro.tv e atualize Stremio & Noiro.", "Manage your connection at noiro.tv, then refresh Stremio & Noiro."));
            help.setPadding(0, Math.round(28 * k), 0, 0);
            list.addView(help);
        } else if (providers == null) {
            TextView loading = TvUi.text(this, k, 26, Ui.regular, TvUi.DIM);
            loading.setText(Ui.tr("Carregando os serviços…", "Loading the services…"));
            loading.setPadding(0, Math.round(30 * k), 0, 0);
            list.addView(loading);
            new Thread(() -> {
                try {
                    List<Providers.Provider> got = Providers.region();
                    main.post(() -> {
                        if (request != generation || isFinishing() || isDestroyed()) return;
                        build(got);
                    });
                } catch (Exception e) {
                    main.post(() -> {
                        if (request != generation || isFinishing() || isDestroyed()) return;
                        loading.setText(Ui.tr("Não foi possível carregar. Verifique a conexão e tente de novo.", "Could not load services. Check your connection and retry."));
                        list.addView(row("retry", null, Ui.string(this, R.string.tmdb_retry), "", v -> build(null)));
                    });
                }
            }).start();
        } else {
            if (providers.isEmpty()) {
                TextView empty = TvUi.text(this, k, 28, Ui.regular, TvUi.DIM);
                empty.setText(Ui.string(this, R.string.tmdb_services_empty));
                list.addView(empty);
                list.addView(row("retry", null, Ui.string(this, R.string.tmdb_retry), "", v -> build(null)));
            }
            for (Providers.Provider p : providers) {
                list.addView(row(p.id, p.logo, p.name, value(p), v -> pick(p, providers)));
            }
        }
        View restore = focusTag == null ? null : list.findViewWithTag(focusTag);
        (restore != null ? restore : list.getChildAt(2)).requestFocus();
    }

    private String value(Providers.Provider p) {
        String pick = Prefs.provider(String.valueOf(p.id));
        if ("off".equals(pick)) return Ui.tr("Desligado", "Off");
        String app = Providers.app(this, p.id, p.name);
        if (app == null) return Ui.tr("Sem app na TV", "No app on the TV");
        return (pick.isEmpty() ? Ui.tr("Automático · ", "Automatic · ") : "") + Providers.label(this, app);
    }

    private void pick(Providers.Provider p, List<Providers.Provider> providers) {
        List<String> values = new ArrayList<>(), labels = new ArrayList<>();
        String official = Providers.officialApp(this, p.name);
        values.add("");
        labels.add(Ui.tr("Automático", "Automatic") + " · " + (official == null ? Ui.tr("sem app oficial", "no official app") : Providers.label(this, official)));
        values.add("off");
        labels.add(Ui.tr("Desligado", "Off"));
        for (String[] a : apps) {
            values.add(a[0]);
            labels.add(a[1]);
        }
        String current = Prefs.provider(String.valueOf(p.id));
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(p.name)
                .setSingleChoiceItems(labels.toArray(new String[0]), Math.max(0, values.indexOf(current)), (d, which) -> {
                    Prefs.setProvider(String.valueOf(p.id), values.get(which));
                    d.dismiss();
                    build(providers);
                })
                .show();
    }

    private View row(Object tag, String logo, String name, String value, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setTag(tag);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Math.round(26 * k), Math.round(14 * k), Math.round(30 * k), Math.round(14 * k));
        if (logo != null) {
            ImageView img = new ImageView(this);
            img.setClipToOutline(true);
            img.setBackground(TvUi.round(0x00000000, 10 * k));
            Images.load(img, logo.isEmpty() ? null : Tmdb.LOGO + logo);
            int s = Math.round(52 * k);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(s, s);
            lp.rightMargin = Math.round(22 * k);
            row.addView(img, lp);
        }
        TextView n = TvUi.text(this, k, 30, Ui.medium, TvUi.INK);
        n.setText(name);
        row.addView(n, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView v = TvUi.text(this, k, 26, Ui.regular, TvUi.DIM);
        v.setText(value);
        row.addView(v);
        row.setFocusable(true);
        row.setOnClickListener(click);
        row.setOnFocusChangeListener((view, has) -> {
            view.setBackground(has ? TvUi.round(TvUi.INK, 18 * k) : null);
            n.setTextColor(has ? 0xFF14161A : TvUi.INK);
            v.setTextColor(has ? 0x9914161A : TvUi.DIM);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Math.round(6 * k);
        row.setLayoutParams(lp);
        return row;
    }
}
