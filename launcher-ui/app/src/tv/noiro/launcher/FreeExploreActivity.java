package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Public catalog browsing and search, with the same TV catalog layout as Home. */
public class FreeExploreActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private KodiHomeView results;
    private int generation;
    private String query = "";
    private FreeCatalog.PublicGenre genre = FreeCatalog.PublicGenre.POPULAR;
    private AccountState owner;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (KidsMode.blockAdultScreen(this)) return;
        Ui.init(this);
        Images.init(this);
        owner = NoiroAccount.current();
        results = new KodiHomeView(this, title -> {}, this::finish, this::search, this::chooseGenre);
        results.setResultCardOpener(card -> FreeDetailActivity.open(this, card));
        setContentView(results);
        load("");
        if (getIntent().getBooleanExtra("search", false)) results.post(this::search);
    }

    private boolean current(AccountState expected) {
        AccountState account = NoiroAccount.current();
        return expected.signedIn() ? account.owns(expected.authKey, expected.uid) : !account.signedIn();
    }

    private void search() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setHint(Ui.tr("Buscar filmes e séries", "Search movies and series"));
        input.setText(query);
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(Ui.tr("Buscar", "Search")).setView(input)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(Ui.string(this, R.string.discover_genres), (d, which) -> chooseGenre())
                .setPositiveButton(Ui.tr("Buscar", "Search"), (d, which) -> load(input.getText().toString())).create();
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            dialog.dismiss(); load(input.getText().toString()); return true;
        });
        dialog.show();
        input.requestFocus();
    }

    private void chooseGenre() {
        FreeCatalog.PublicGenre[] choices = FreeCatalog.PublicGenre.values();
        String[] names = new String[choices.length];
        for (int i = 0; i < choices.length; i++) names[i] = genreName(choices[i]);
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(Ui.string(this, R.string.discover_genres))
                .setItems(names, (dismissed, which) -> load("", choices[which]))
                .setNegativeButton(android.R.string.cancel, null).show();
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        // Leave room for the title and Cancel while the list scrolls with the remote.
        dialog.getWindow().setLayout(ViewGroup.LayoutParams.WRAP_CONTENT, screenHeight * 4 / 5);
    }

    private String genreName(FreeCatalog.PublicGenre choice) {
        int label;
        switch (choice) {
            case ACTION: label = R.string.discover_genre_action; break;
            case ANIMATION: label = R.string.discover_genre_animation; break;
            case COMEDY: label = R.string.discover_genre_comedy; break;
            case CRIME: label = R.string.discover_genre_crime; break;
            case DOCUMENTARY: label = R.string.discover_genre_documentary; break;
            case DRAMA: label = R.string.discover_genre_drama; break;
            case FAMILY: label = R.string.discover_genre_family; break;
            default: label = R.string.discover_genre_popular;
        }
        return Ui.string(this, label);
    }

    private void load(String value) { load(value, FreeCatalog.PublicGenre.POPULAR); }

    private void load(String value, FreeCatalog.PublicGenre selection) {
        genre = selection;
        query = value.trim();
        if (query.length() > 120) query = query.substring(0, 120);
        String searched = query;
        int run = ++generation;
        AccountState expected = owner;
        String title = selection == FreeCatalog.PublicGenre.POPULAR
                ? Ui.tr("Descobrir", "Discover") : genreName(selection);
        results.startResults(searched.isEmpty() ? title : searched, true);
        io.execute(() -> {
            try {
                List<StudioHome.Row> rows = searched.isEmpty() ? FreeCatalog.genre(selection) : FreeCatalog.search(searched);
                main.post(() -> {
                    if (run != generation || isFinishing() || isDestroyed() || !current(expected)) return;
                    int slot = 0;
                    for (StudioHome.Row row : rows) results.resultCards(slot++, row.name, row.cards, null, null);
                    results.resultMessage(Ui.tr("Nenhum título encontrado.", "No titles found."));
                    results.focusResults();
                });
            } catch (Exception unavailable) {
                main.post(() -> {
                    if (run == generation && !isFinishing() && !isDestroyed() && current(expected))
                        results.resultMessage("Couldn't load catalogs. Open Search to try again.");
                });
            }
        });
    }

    @Override protected void onResume() {
        super.onResume();
        if (!current(owner)) { owner = NoiroAccount.current(); load(query, genre); }
        results.resume();
    }
    @Override protected void onPause() { results.pause(); super.onPause(); }
    @Override protected void onDestroy() {
        generation++;
        io.shutdownNow();
        if (results != null) results.destroy();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (results == null || !results.back()) super.onBackPressed();
    }
}
