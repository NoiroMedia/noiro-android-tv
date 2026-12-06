package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.UUID;
import java.util.function.Consumer;

/** Viewer profiles for the Noiro account already linked to the verified Stremio session. */
public class ViewerProfilesActivity extends Activity {
    private LinearLayout content;
    private AlertDialog dialog;
    private AccountState owner;
    private boolean active;
    private int generation;
    private float scale;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (KidsMode.blockAdultScreen(this)) return;
        Ui.init(this);
        scale = TvUi.k(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(TvUi.BG);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Math.round(280 * scale), Math.round(56 * scale),
                Math.round(280 * scale), Math.round(56 * scale));
        scroll.addView(content);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        if (KidsMode.blockAdultScreen(this) || content == null) return;
        active = true;
        owner = NoiroAccount.current();
        if (authorized()) openProfiles();
        else showConnection();
    }

    @Override protected void onPause() {
        active = false;
        generation++;
        if (dialog != null) dialog.dismiss();
        super.onPause();
    }

    private boolean authorized() {
        return AppIdentity.standalone(this) && NoiroAccount.ready() && StudioHome.current(owner);
    }

    private void title() {
        content.removeAllViews();
        TextView title = TvUi.text(this, scale, 46, Ui.displaySemibold, TvUi.INK);
        title.setText(Ui.tr("Perfis", "Profiles"));
        content.addView(title);
        if (AppIdentity.appFirst(this)) button(Ui.string(this, R.string.kids_manage), () -> KidsActivity.manage(this));
    }

    private void line(String message) {
        TextView label = TvUi.text(this, scale, 25, Ui.regular, TvUi.DIM);
        label.setText(message);
        label.setPadding(0, Math.round(11 * scale), 0, Math.round(11 * scale));
        content.addView(label);
    }

    private TextView button(String label, Runnable action) {
        TextView button = TvUi.button(this, scale, label, view -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = Math.round(12 * scale);
        content.addView(button, params);
        return button;
    }

    private void showConnection() {
        title();
        if (!NoiroAccount.current().signedIn()) {
            line(Ui.tr("Conecte o Stremio para acessar seus perfis Noiro.",
                    "Connect Stremio to access your Noiro profiles."));
            button(Ui.tr("Conectar Stremio", "Connect Stremio"),
                    () -> startActivity(new Intent(this, OnboardingActivity.class).putExtra("manage", true))).requestFocus();
        } else {
            line(Ui.tr("Os perfis usam uma conta Noiro Supporter vinculada a este Stremio.",
                    "Profiles use a Noiro Supporter account linked to this Stremio account."));
            button(Ui.tr("Conexão da conta", "Account connection"),
                    () -> startActivity(new Intent(this, OnboardingActivity.class)
                            .putExtra("manage", true).putExtra("cloud_info", true))).requestFocus();
        }
        button(Ui.tr("Voltar", "Back"), this::finish);
    }

    private void openProfiles() {
        AccountState expected = owner;
        request(Ui.tr("Carregando perfis…", "Loading profiles…"), () -> StudioHome.profileSnapshot(expected),
                failure -> showFailure(failureMessage(failure)));
    }

    private void showProfiles(StudioHome.ProfileSnapshot snapshot) {
        title();
        String current = StudioHome.selection(this, owner);
        TextView initial = null;
        for (StudioHome.Profile profile : snapshot.entries) {
            boolean selected = current.equals(profile.id);
            String label = selected ? profile.name + Ui.tr(" · Em uso", " · In use") : profile.name;
            TextView row = button(label, () -> choose(snapshot, profile, selected));
            if (initial == null || selected) initial = row;
        }
        if (!snapshot.canEdit())
            line(Ui.tr("As alterações de perfil ainda não estão disponíveis neste servidor.",
                    "Profile changes are unavailable on this server."));
        else if (snapshot.entries.size() < StudioHome.PROFILE_LIMIT) {
            TextView add = button(Ui.tr("Adicionar perfil", "Add profile"), () -> {
                StudioHome.Profile draft = new StudioHome.Profile(UUID.randomUUID().toString().replace("-", ""),
                        "", "initials", "#1E88E5", 0);
                edit(snapshot, draft, "", "");
            });
            if (initial == null) initial = add;
        }
        TextView back = button(Ui.tr("Voltar", "Back"), this::finish);
        (initial == null ? back : initial).requestFocus();
    }

    private void choose(StudioHome.ProfileSnapshot snapshot, StudioHome.Profile profile, boolean selected) {
        if (!authorized()) { showConnection(); return; }
        if (!snapshot.canEdit() || !profile.canRename()) {
            select(profile);
            return;
        }
        String use = selected ? Ui.tr("Continuar neste perfil", "Keep using this profile")
                : Ui.tr("Usar nesta TV", "Use on this TV");
        dialog = new AlertDialog.Builder(this, R.style.Noiro_MenuDialog).setTitle(profile.name)
                .setItems(new String[]{use, Ui.tr("Renomear perfil", "Rename profile")}, (dismissed, action) -> {
                    if (action == 0) select(profile);
                    else edit(snapshot, profile, profile.name, "");
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void select(StudioHome.Profile profile) {
        if (!authorized()) { showConnection(); return; }
        StudioHome.select(this, owner, profile.id);
        finish();
    }

    private void edit(StudioHome.ProfileSnapshot snapshot, StudioHome.Profile profile, String value, String error) {
        if (!authorized()) { showConnection(); return; }
        boolean creating = profile.revision == 0;
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setHint(Ui.tr("Nome do perfil", "Profile name"));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});
        input.setText(value);
        input.setSelection(input.length());
        if (!error.isEmpty()) input.setError(error);
        String heading = creating ? Ui.tr("Adicionar perfil", "Add profile") : Ui.tr("Renomear perfil", "Rename profile");
        AlertDialog editor = new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(heading).setView(input)
                .setPositiveButton(Ui.tr("Salvar", "Save"), null).setNegativeButton(android.R.string.cancel, null).create();
        editor.setOnShowListener(shown -> {
            input.requestFocus();
            editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                String name = input.getText().toString().trim();
                if (name.isEmpty() || name.chars().anyMatch(c -> c < 32 || c == 127)) {
                    input.setError(Ui.tr("Digite um nome de perfil válido.", "Enter a valid profile name."));
                    return;
                }
                editor.dismiss();
                if (!creating && name.equals(profile.name)) return;
                AccountState expected = owner;
                request(Ui.tr("Salvando perfil…", "Saving profile…"),
                        () -> StudioHome.saveProfile(expected, snapshot, profile, name),
                        failure -> {
                            if (code(failure).equals("profile_name_in_use")) {
                                showProfiles(snapshot);
                                edit(snapshot, profile, name, Ui.tr("Esse nome já está em uso.", "That name is in use."));
                            } else showFailure(failureMessage(failure));
                        });
            });
            input.setOnEditorActionListener((view, action, key) -> action == EditorInfo.IME_ACTION_DONE
                    && editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        });
        editor.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog = editor;
        editor.show();
    }

    private interface ProfileRequest {
        StudioHome.ProfileSnapshot run() throws Exception;
    }

    private void request(String message, ProfileRequest operation, Consumer<Exception> onError) {
        if (!authorized()) { showConnection(); return; }
        title();
        line(message);
        button(Ui.tr("Voltar", "Back"), this::finish);
        int run = ++generation;
        AccountState expected = owner;
        new Thread(() -> {
            try {
                StudioHome.ProfileSnapshot snapshot = operation.run();
                runOnUiThread(() -> {
                    if (returnToProfiles(run, expected)) showProfiles(snapshot);
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (returnToProfiles(run, expected)) onError.accept(failure);
                });
            }
        }, "noiro-viewer-profiles").start();
    }

    private boolean returnToProfiles(int run, AccountState expected) {
        if (!active || run != generation || isFinishing() || isDestroyed()) return false;
        if (StudioHome.current(expected) && authorized()) return true;
        showConnection();
        return false;
    }

    private void showFailure(String message) {
        title();
        line(message);
        button(Ui.tr("Recarregar perfis", "Reload profiles"), this::openProfiles).requestFocus();
        button(Ui.tr("Voltar", "Back"), this::finish);
    }

    private static String code(Exception failure) {
        return failure instanceof AccountHttp.Failure ? ((AccountHttp.Failure) failure).code : "";
    }

    private static String failureMessage(Exception failure) {
        switch (code(failure)) {
            case "viewer_profiles_changed":
            case "profile_deleted":
            case "account_binding_changed":
            case "account_mismatch":
                return Ui.tr("Os perfis mudaram. Recarregue antes de tentar novamente.",
                        "The profiles changed. Reload before trying again.");
            case "profile_limit":
                return Ui.tr("A conta já tem o limite de seis perfis.", "This account already has six profiles.");
            case "studio_not_enabled":
            case "server_update_required":
                return Ui.tr("Os perfis não estão disponíveis neste servidor.", "Profiles are unavailable on this server.");
            case "account_unavailable":
            case "account_link_required":
            case "supporter_required":
                return Ui.tr("Verifique a conexão da conta Noiro e tente novamente.",
                        "Check the Noiro account connection and try again.");
            default:
                return Ui.tr("Não foi possível confirmar a solicitação. Recarregue os perfis.",
                        "Couldn't confirm the request. Reload the profiles.");
        }
    }
}
