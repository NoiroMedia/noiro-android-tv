package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Native email/password sign-in. Stremio remains an optional, separately managed connection. */
public class NoiroIdentityActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object loginGuard = new Object();
    private volatile int generation;
    private volatile boolean active;
    private LinearLayout content;
    private EditText email, password;
    private TextView status, submit;
    private Thread worker;
    private NoiroIdentitySession.Ticket loginTicket;
    private NoiroIdentityState displayed = NoiroIdentityState.EMPTY;
    private float k;
    private boolean connected;

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (!active) return;
            if (connected && !displayed.sameSession(NoiroIdentity.current())) {
                showUnavailable(text(R.string.native_account_session_expired));
            }
            main.postDelayed(this, 1000L);
        }
    };

    private String text(int id) { return Ui.string(this, id); }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (KidsMode.blockAdultScreen(this)) return;
        Ui.init(this);
        NoiroIdentity.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        k = TvUi.k(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(TvUi.BG);
        scroll.setSaveEnabled(false);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setSaveEnabled(false);
        content.setSaveFromParentEnabled(false);
        content.setPadding(Math.round(340 * k), Math.round(60 * k), Math.round(340 * k), Math.round(60 * k));
        scroll.addView(content);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        active = true;
        if (NoiroIdentity.current().present()) { showConnected(""); refresh(); }
        else capabilities();
        main.post(watch);
    }

    @Override protected void onPause() {
        // Cancellation and credential adoption use the same lock: either login
        // commits first, or leaving this screen prevents it from being saved.
        synchronized (loginGuard) {
            active = false;
            generation++;
            if (loginTicket != null) NoiroIdentity.cancel(loginTicket);
            loginTicket = null;
        }
        clearPassword();
        if (worker != null) worker.interrupt();
        main.removeCallbacksAndMessages(null);
        super.onPause();
    }

    private boolean current(int run) { return active && generation == run && !isFinishing() && !isDestroyed(); }

    private void clearPassword() {
        if (password != null) password.setText("");
    }

    private void reset() {
        clearPassword();
        email = password = null;
        connected = false;
        content.removeAllViews();
        line(text(R.string.native_account_title), 52, TvUi.INK);
        if (BuildConfig.NOIRO_ACCOUNT_LAB) line(text(R.string.native_account_signin_help), 25, TvUi.DIM);
    }

    private TextView line(String value, int size, int color) {
        TextView label = TvUi.text(this, k, size, size > 40 ? Ui.displaySemibold : Ui.regular, color);
        label.setText(value);
        label.setPadding(0, Math.round(10 * k), 0, Math.round(10 * k));
        content.addView(label);
        return label;
    }

    private TextView button(String label, View.OnClickListener action) {
        TextView button = TvUi.button(this, k, label, action);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = Math.round(16 * k);
        content.addView(button, params);
        return button;
    }

    private EditText field(int title, int input, int limit) {
        line(text(title), 25, TvUi.DIM);
        EditText field = new EditText(this);
        field.setTextColor(TvUi.INK);
        field.setHintTextColor(TvUi.DIM);
        field.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 29 * k);
        field.setTypeface(Ui.regular);
        field.setInputType(input);
        field.setSingleLine(true);
        field.setSaveEnabled(false);
        field.setSaveFromParentEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_NEXT);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        field.setContentDescription(text(title));
        field.setPadding(Math.round(24 * k), Math.round(14 * k), Math.round(24 * k), Math.round(14 * k));
        field.setBackground(TvUi.round(TvUi.CARD, 12 * k));
        field.setOnFocusChangeListener((view, focused) -> view.setBackground(TvUi.round(focused ? 0xFF303640 : TvUi.CARD, 12 * k)));
        content.addView(field, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(72 * k)));
        return field;
    }

    private void navigation() {
        button(text(R.string.native_account_stremio), view -> startActivity(new Intent(this, OnboardingActivity.class).putExtra("manage", true)));
        button(text(R.string.native_account_back), view -> finish());
    }

    private void capabilities() {
        final int run = ++generation;
        reset();
        status = line(text(R.string.native_account_connecting), 27, TvUi.DIM);
        navigation();
        worker = new Thread(() -> {
            try {
                boolean available = NoiroIdentity.available();
                main.post(() -> {
                    if (!current(run)) return;
                    if (available) showLogin("");
                    else showUnavailable(text(R.string.native_account_unavailable));
                });
            } catch (Exception failure) {
                main.post(() -> { if (current(run)) showUnavailable(message(failure)); });
            }
        }, "noiro-native-capabilities");
        worker.start();
    }

    private void showUnavailable(String message) {
        reset();
        line(message, 27, TvUi.DIM);
        button(text(R.string.native_account_retry), view -> capabilities()).requestFocus();
        navigation();
    }

    private void showLogin(String message) {
        reset();
        if (!BuildConfig.NOIRO_ACCOUNT_LAB) line(text(R.string.native_account_signin_help), 27, TvUi.DIM);
        email = field(R.string.native_account_email, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 254);
        password = field(R.string.native_account_password, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 128);
        password.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
        password.setOnEditorActionListener((field, action, event) -> {
            if (action == EditorInfo.IME_ACTION_DONE) { signIn(); return true; }
            return false;
        });
        status = line(message, 24, TvUi.DIM);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        submit = button(text(R.string.native_account_signin), view -> signIn());
        navigation();
        email.requestFocus();
    }

    private void signIn() {
        if (email == null || password == null || !submit.isEnabled()) return;
        final String address = email.getText().toString().trim();
        if (!address.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") || password.length() < 10) {
            status.setText(text(R.string.native_account_invalid_input));
            return;
        }
        final char[] secret = new char[password.length()];
        password.getText().getChars(0, secret.length, secret, 0);
        clearPassword();
        email.setEnabled(false); password.setEnabled(false); submit.setEnabled(false);
        status.setText(text(R.string.native_account_connecting));
        final int run = ++generation;
        final NoiroIdentitySession.Ticket ticket = NoiroIdentity.beginLogin();
        loginTicket = ticket;
        worker = new Thread(() -> {
            try {
                final NoiroIdentityState result = NoiroIdentity.login(address, secret);
                // Persist under the generation guard before queuing UI work. A paused
                // Activity can discard callbacks without leaving an adopted token in one.
                try {
                    synchronized (loginGuard) {
                        if (!current(run) || !NoiroIdentity.isCurrent(ticket)
                                || !NoiroIdentity.accept(ticket, result)) { revokeUnused(result); return; }
                    }
                } catch (Exception storage) {
                    revokeUnused(result);
                    NoiroIdentity.cancel(ticket);
                    main.post(() -> {
                        if (!current(run)) return;
                        loginTicket = null;
                        showLogin(text(R.string.native_account_storage_failed));
                    });
                    return;
                }
                main.post(() -> {
                    if (!current(run)) return;
                    loginTicket = null;
                    showConnected("");
                });
            } catch (Exception failure) {
                main.post(() -> {
                    if (!current(run) || !NoiroIdentity.isCurrent(ticket)) return;
                    NoiroIdentity.cancel(ticket);
                    loginTicket = null;
                    showLogin(message(failure));
                });
            } finally {
                java.util.Arrays.fill(secret, '\0');
            }
        }, "noiro-native-signin");
        worker.start();
    }

    private static void revokeUnused(NoiroIdentityState state) {
        new Thread(() -> {
            try { NoiroIdentity.revoke(state); }
            catch (Exception unavailable) { /* No credentials are retained by the app for an abandoned login. */ }
        }, "noiro-native-cancel-signin").start();
    }

    private void showConnected(String message) {
        reset();
        displayed = NoiroIdentity.current();
        if (!displayed.present()) { showUnavailable(text(R.string.native_account_session_expired)); return; }
        connected = true;
        line(displayed.displayName.isEmpty() ? displayed.username : displayed.displayName, 34, TvUi.INK);
        line(displayed.email, 27, TvUi.DIM);
        status = line(message.isEmpty() ? text(R.string.native_account_connected) : message, 26, TvUi.DIM);
        button(text(R.string.native_account_refresh), view -> refresh()).requestFocus();
        button(text(R.string.native_account_signout), view -> confirmSignOut());
        navigation();
    }

    private void refresh() {
        final int run = ++generation;
        final NoiroIdentitySession.Ticket ticket = NoiroIdentity.snapshot();
        status.setText(text(R.string.native_account_connecting));
        worker = new Thread(() -> {
            try {
                NoiroIdentity.refresh(ticket);
                main.post(() -> { if (current(run)) showConnected(""); });
            } catch (Exception failure) {
                main.post(() -> {
                    if (!current(run)) return;
                    if (NoiroIdentity.current().present()) showConnected(message(failure));
                    else showUnavailable(message(failure));
                });
            }
        }, "noiro-native-profile");
        worker.start();
    }

    private void confirmSignOut() {
        final NoiroIdentitySession.Ticket ticket = NoiroIdentity.snapshot();
        new AlertDialog.Builder(this).setTitle(text(R.string.native_account_signout))
                .setMessage(text(R.string.native_account_signout_help))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.native_account_signout, (dialog, which) -> signOut(ticket)).show();
    }

    private void signOut(NoiroIdentitySession.Ticket ticket) {
        final int run = ++generation;
        try {
            if (!NoiroIdentity.clear(ticket)) return;
        } catch (Exception storage) {
            revokeUnused(ticket.owner);
            showUnavailable(text(R.string.native_account_storage_failed));
            return;
        }
        reset();
        status = line(text(R.string.native_account_signing_out), 27, TvUi.DIM);
        navigation();
        worker = new Thread(() -> {
            String result;
            try { NoiroIdentity.revoke(ticket.owner); result = text(R.string.native_account_signed_out); }
            catch (NoiroIdentityHttp.Failure failure) {
                result = text(failure.code.equals("authentication_required") ? R.string.native_account_signed_out : R.string.native_account_local_signout);
            } catch (Exception unavailable) { result = text(R.string.native_account_local_signout); }
            final String message = result;
            main.post(() -> { if (current(run)) showUnavailable(message); });
        }, "noiro-native-signout");
        worker.start();
    }

    private String message(Exception failure) {
        String code = failure instanceof NoiroIdentityHttp.Failure ? ((NoiroIdentityHttp.Failure) failure).code : "service_unavailable";
        if (code.equals("invalid_credentials")) return text(R.string.native_account_invalid_credentials);
        if (code.equals("authentication_required")) return text(R.string.native_account_session_expired);
        if (code.equals("rate_limited")) return text(R.string.native_account_rate_limited);
        if (code.equals("invalid_request")) return text(R.string.native_account_invalid_input);
        return text(R.string.native_account_unavailable);
    }
}
