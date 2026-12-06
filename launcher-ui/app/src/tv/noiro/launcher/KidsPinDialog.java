package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

final class KidsPinDialog {
    enum Mode { ENTER, CREATE, CHANGE }

    interface Submit {
        KidsProfileStore.Result run(char[] first, char[] second);
    }

    private KidsPinDialog() {}

    static void show(Activity activity, int title, CharSequence message, Mode mode, KidsProfileStore store,
                     Submit action, Runnable saved) {
        LinearLayout fields = new LinearLayout(activity);
        fields.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(TvUi.k(activity) * 52);
        fields.setPadding(padding, 0, padding, padding / 2);
        fields.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        EditText first = field(activity, mode == Mode.CREATE ? R.string.kids_new_pin : R.string.kids_enter_pin);
        fields.addView(first);
        EditText second = mode == Mode.CHANGE ? field(activity, R.string.kids_new_pin) : null;
        if (second != null) fields.addView(second);
        EditText confirm = mode == Mode.ENTER ? null : field(activity, R.string.kids_repeat_pin);
        if (confirm != null) fields.addView(confirm);
        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.Noiro_MenuDialog)
                .setTitle(text(activity, title)).setMessage(message).setView(fields)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(text(activity, R.string.kids_confirm), null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        EditText last = confirm == null ? first : confirm;
        dialog.setOnShowListener(ignored -> {
            first.requestFocus();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
                char[] current = copyAndClear(first);
                char[] next = second == null ? new char[0] : copyAndClear(second);
                if (confirm != null) {
                    char[] repeated = copyAndClear(confirm);
                    boolean matches = Arrays.equals(mode == Mode.CHANGE ? next : current, repeated);
                    Arrays.fill(repeated, (char) 0);
                    if (!matches) {
                        Arrays.fill(current, (char) 0);
                        Arrays.fill(next, (char) 0);
                        error(confirm, activity, R.string.kids_pin_mismatch);
                        return;
                    }
                }
                dialog.setCancelable(false);
                button.setEnabled(false);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                fields.setEnabled(false);
                first.setEnabled(false);
                if (second != null) second.setEnabled(false);
                if (confirm != null) confirm.setEnabled(false);
                new Thread(() -> {
                    KidsProfileStore.Result result;
                    try { result = action.run(current, next); }
                    catch (RuntimeException unavailable) { result = KidsProfileStore.Result.STORAGE_ERROR; }
                    finally { Arrays.fill(current, (char) 0); Arrays.fill(next, (char) 0); }
                    final KidsProfileStore.Result response = result;
                    activity.runOnUiThread(() -> {
                        if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) return;
                        if (response == KidsProfileStore.Result.OK) {
                            dialog.dismiss();
                            saved.run();
                            return;
                        }
                        fields.setEnabled(true);
                        first.setEnabled(true);
                        if (second != null) second.setEnabled(true);
                        if (confirm != null) confirm.setEnabled(true);
                        dialog.setCancelable(true);
                        button.setEnabled(true);
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                        first.requestFocus();
                        first.setError(resultMessage(activity, store, response));
                    });
                }, "noiro-kids-pin").start();
            });
            last.setOnEditorActionListener((view, id, event) -> id == EditorInfo.IME_ACTION_DONE
                    && dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        });
        dialog.setOnDismissListener(ignored -> {
            first.getText().clear();
            if (second != null) second.getText().clear();
            if (confirm != null) confirm.getText().clear();
        });
        dialog.show();
    }

    static CharSequence resultMessage(Activity activity, KidsProfileStore store, KidsProfileStore.Result result) {
        switch (result) {
            case INVALID_PIN: return text(activity, R.string.kids_invalid_pin);
            case WRONG_PIN: return text(activity, R.string.kids_wrong_pin);
            case LOCKED:
                return String.format(Ui.locale(), text(activity, R.string.kids_wait),
                        Math.max(1L, TimeUnit.MILLISECONDS.toSeconds(store.retryAfterMillis() + 999)));
            case LIMIT_REACHED: return text(activity, R.string.kids_list_full);
            case INVALID_ENTRY: return text(activity, R.string.kids_invalid_entry);
            default: return text(activity, R.string.kids_storage_unavailable);
        }
    }

    static void notify(Activity activity, int resource) {
        Toast.makeText(activity, text(activity, resource), Toast.LENGTH_SHORT).show();
    }

    private static EditText field(Activity activity, int hint) {
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setHint(text(activity, hint));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        return input;
    }

    private static char[] copyAndClear(EditText field) {
        Editable typed = field.getText();
        char[] result = new char[typed.length()];
        typed.getChars(0, typed.length(), result, 0);
        typed.clear();
        return result;
    }

    private static void error(EditText field, Activity activity, int message) {
        field.requestFocus();
        field.setError(text(activity, message));
    }

    static String text(Activity activity, int resource) { return Ui.string(activity, resource); }
}
