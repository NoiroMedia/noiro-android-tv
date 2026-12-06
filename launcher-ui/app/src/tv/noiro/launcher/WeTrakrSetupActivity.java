package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Links the current TV viewer to WeTrakr using OAuth device authorization. */
public final class WeTrakrSetupActivity extends Activity {
    private static final String CLIENT_SETTINGS = "https://wetrakr.com/profile/settings/api";
    private final Handler main = new Handler(Looper.getMainLooper());
    private AccountState owner;
    private LinearLayout content;
    private ScrollView scroll;
    private EditText input;
    private TextView pendingStatus, retry;
    private Thread pairingWorker;
    private int pairingGeneration;
    private float k;
    private String clientId = "";
    private boolean visible;
    private final Runnable updatePending = this::showPending;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (KidsMode.blockAdultScreen(this)) return;
        Ui.init(this);
        owner = NoiroAccount.current();
        if (!owner.signedIn() || !AppIdentity.standalone(this)) {
            finish();
            return;
        }
        clientId = preferredClientId();
        k = TvUi.k(this);
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(TvUi.BG);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(size(220), size(60), size(220), size(60));
        scroll.addView(content);
        setContentView(scroll);
        showConfiguration(0, false);
    }

    @Override protected void onResume() {
        super.onResume();
        if (!ownsSession()) {
            stopPairing();
            finish();
            return;
        }
        visible = true;
        showPending();
    }

    @Override protected void onPause() {
        visible = false;
        main.removeCallbacks(updatePending);
        super.onPause();
    }

    @Override protected void onDestroy() {
        stopPairing();
        main.removeCallbacks(updatePending);
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (pairingWorker == null) super.onBackPressed();
        else cancelPairing();
    }

    private boolean ownsSession() {
        return owner != null && NoiroAccount.current().owns(owner.authKey, owner.uid);
    }

    private String text(int id) { return Ui.string(this, id); }

    private String preferredClientId() {
        String saved = WeTrakrSync.clientId(this, owner);
        return saved.isEmpty() ? Config.WETRAKR_CLIENT_ID : saved;
    }

    private int size(int pixels) { return Math.round(pixels * k); }

    private void resetContent() {
        main.removeCallbacks(updatePending);
        pendingStatus = null;
        retry = null;
        content.removeAllViews();
        scroll.scrollTo(0, 0);
        TextView title = TvUi.text(this, k, 52, Ui.displaySemibold, TvUi.INK);
        title.setText(text(R.string.wetrakr_title));
        content.addView(title);
    }

    private TextView line(LinearLayout box, String label, int size, int color) {
        TextView line = TvUi.text(this, k, size, Ui.regular, color);
        line.setText(label);
        line.setPadding(0, size(14), 0, 0);
        box.addView(line);
        return line;
    }

    private TextView button(int label, View.OnClickListener click) {
        TextView button = TvUi.button(this, k, text(label), click);
        LinearLayout.LayoutParams area = new LinearLayout.LayoutParams(-1, -2);
        area.topMargin = size(14);
        content.addView(button, area);
        return button;
    }

    private void showConfiguration(int feedback, boolean focusInput) {
        resetContent();
        boolean connected = WeTrakrSync.connected(this, owner);
        line(content, text(connected ? R.string.wetrakr_connected : R.string.wetrakr_disconnected), 30, TvUi.INK);
        line(content, String.format(Ui.locale(), text(R.string.wetrakr_help), CLIENT_SETTINGS), 27, TvUi.DIM);
        input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setSaveEnabled(false);
        input.setHint(text(R.string.wetrakr_client_id));
        input.setTextColor(TvUi.INK);
        input.setHintTextColor(TvUi.DIM);
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 29 * k);
        input.setText(clientId);
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE && (event == null
                    || event.getKeyCode() != KeyEvent.KEYCODE_ENTER || event.getAction() != KeyEvent.ACTION_UP)) return false;
            connect();
            return true;
        });
        content.addView(input, new LinearLayout.LayoutParams(-1, size(80)));
        if (feedback != 0) {
            TextView status = line(content, text(feedback), 27, TvUi.INK);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        }
        button(R.string.wetrakr_connect, view -> connect());
        if (connected) {
            pendingStatus = line(content, "", 27, TvUi.DIM);
            pendingStatus.setVisibility(View.GONE);
            retry = button(R.string.wetrakr_retry, view -> {
                WeTrakrSync.retry(this, owner);
                showPending();
            });
            retry.setVisibility(View.GONE);
            button(R.string.wetrakr_disconnect, view -> confirmDisconnect());
            showPending();
        }
        TextView done = button(R.string.wetrakr_done, view -> finish());
        if (focusInput || !connected) input.requestFocus();
        else done.requestFocus();
    }

    private void showPending() {
        main.removeCallbacks(updatePending);
        if (pendingStatus == null || !visible || !ownsSession()) return;
        int pending = WeTrakrSync.pendingCount(this, owner);
        pendingStatus.setVisibility(pending == 0 ? View.GONE : View.VISIBLE);
        retry.setVisibility(pending == 0 ? View.GONE : View.VISIBLE);
        if (pending == 0) return;
        pendingStatus.setText(String.format(Ui.locale(), text(R.string.wetrakr_pending), pending));
        main.postDelayed(updatePending, 1500);
    }

    private void connect() {
        if (pairingWorker != null || !ownsSession()) return;
        clientId = input.getText().toString().trim();
        if (clientId.isEmpty()) {
            input.setError(text(R.string.wetrakr_client_required));
            input.requestFocus();
            return;
        }
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(input.getWindowToken(), 0);
        String requestedClient = clientId;
        int request = ++pairingGeneration;
        resetContent();
        line(content, text(R.string.wetrakr_requesting), 28, TvUi.INK);
        button(android.R.string.cancel, view -> cancelPairing()).requestFocus();
        pairingWorker = new Thread(() -> {
            try {
                WeTrakrSync.Pairing pairing = WeTrakrSync.beginPairing(requestedClient);
                if (Thread.currentThread().isInterrupted()) return;
                Bitmap qr = TvUi.qrBitmap(Qr.encode(pairing.verificationUrl), size(300));
                main.post(() -> {
                    if (canDeliver(request)) showPairing(pairing, qr);
                });
                boolean connected = WeTrakrSync.finishPairing(this, owner, pairing);
                main.post(() -> completePairing(request, connected ? 0 : R.string.wetrakr_storage_failed));
            } catch (AccountHttp.Failure failure) {
                main.post(() -> completePairing(request, pairingError(failure.code)));
            } catch (Exception unavailable) {
                main.post(() -> completePairing(request, R.string.wetrakr_unavailable));
            }
        }, "wetrakr-pairing");
        pairingWorker.start();
    }

    private boolean canDeliver(int request) {
        return request == pairingGeneration && ownsSession() && !isFinishing() && !isDestroyed();
    }

    private void showPairing(WeTrakrSync.Pairing pairing, Bitmap bitmap) {
        resetContent();
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, size(28), 0, size(20));
        content.addView(row);
        ImageView qr = new ImageView(this);
        qr.setImageBitmap(bitmap);
        qr.setContentDescription(text(R.string.wetrakr_qr));
        row.addView(qr, new LinearLayout.LayoutParams(bitmap.getWidth(), bitmap.getHeight()));
        LinearLayout instructions = new LinearLayout(this);
        instructions.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams area = new LinearLayout.LayoutParams(0, -2, 1);
        area.leftMargin = size(36);
        row.addView(instructions, area);
        line(instructions, text(R.string.wetrakr_pair_help), 27, TvUi.INK);
        line(instructions, pairing.verificationUrl, 27, TvUi.INK);
        TextView code = TvUi.text(this, k, 56, Ui.displaySemibold, TvUi.INK);
        code.setText(pairing.userCode);
        code.setContentDescription(String.format(Ui.locale(), text(R.string.wetrakr_code), pairing.userCode));
        code.setPadding(0, size(16), 0, size(12));
        instructions.addView(code);
        line(instructions, text(R.string.wetrakr_waiting), 26, TvUi.DIM);
        button(android.R.string.cancel, view -> cancelPairing()).requestFocus();
    }

    private void completePairing(int request, int feedback) {
        if (!canDeliver(request)) return;
        pairingWorker = null;
        if (feedback == 0) clientId = WeTrakrSync.clientId(this, owner);
        showConfiguration(feedback, feedback == R.string.wetrakr_invalid_client);
    }

    private void cancelPairing() {
        stopPairing();
        showConfiguration(0, false);
    }

    private void stopPairing() {
        pairingGeneration++;
        if (pairingWorker != null) pairingWorker.interrupt();
        pairingWorker = null;
    }

    private void confirmDisconnect() {
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(text(R.string.wetrakr_disconnect))
                .setMessage(text(R.string.wetrakr_disconnect_help))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(text(R.string.wetrakr_disconnect), (dialog, which) -> {
                    if (!ownsSession()) return;
                    boolean removed = WeTrakrSync.disconnect(this, owner);
                    if (removed) clientId = preferredClientId();
                    showConfiguration(removed ? 0 : R.string.wetrakr_storage_failed, false);
                }).show();
    }

    private static int pairingError(String code) {
        switch (code) {
            case "authorization_declined": return R.string.wetrakr_declined;
            case "expired_token": return R.string.wetrakr_expired;
            case "invalid_client": return R.string.wetrakr_invalid_client;
            default: return R.string.wetrakr_unavailable;
        }
    }
}
