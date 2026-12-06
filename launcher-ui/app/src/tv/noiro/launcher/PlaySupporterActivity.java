package tv.noiro.launcher;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Google Play catalogue and purchase status for the connected Stremio account. */
public final class PlaySupporterActivity extends Activity implements PlayBilling.Listener {
    private static final String PLAY_MANAGE = "https://play.google.com/store/account/subscriptions"
            + "?sku=noiro_supporter&package=tv.noiro.androidtv";
    private final ExecutorService requests = Executors.newSingleThreadExecutor();
    private final Map<String, TextView> buttons = new HashMap<>();
    private final Map<String, PlayBilling.Purchase> verifying = new HashMap<>();
    private final Set<String> pendingPurchases = new HashSet<>();
    private LinearLayout content;
    private TextView accountStatus, playStatus, connectAccount, restore;
    private PlayBilling billing;
    private AccountState owner = AccountState.EMPTY;
    private float scale;
    private String accountId = "";
    private boolean connected, checkingAccount, accountCheckFailed, existingSupporter, purchasing, restoreRequested;
    private boolean checkedPlayPurchases;
    private int notice;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (!BuildConfig.PLAY_DISTRIBUTION) { finish(); return; }
        Ui.init(this);
        NoiroAccount.init(this);
        scale = TvUi.k(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(TvUi.BG);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(px(320), px(60), px(320), px(55));
        scroll.addView(content);
        setContentView(scroll);
        line(text(R.string.play_supporter_title), 52, TvUi.INK);
        line(text(R.string.play_supporter_intro), 27, TvUi.DIM);
        accountStatus = line("", 26, TvUi.DIM);
        playStatus = line("", 26, TvUi.INK);
        playStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        plan("monthly");
        plan("yearly");
        plan("lifetime");
        line(text(R.string.play_supporter_terms), 22, TvUi.DIM);
        connectAccount = button(text(R.string.play_supporter_connect), () -> startActivity(
                new Intent(this, OnboardingActivity.class).putExtra("manage", true)));
        button(text(R.string.play_supporter_retry), this::refresh);
        restore = button(text(R.string.play_supporter_restore), () -> checkPlayPurchases(true));
        button(text(R.string.play_supporter_manage), this::manage);
        button(text(R.string.native_account_back), this::finish);
    }

    @Override protected void onResume() {
        super.onResume();
        if (content == null) return;
        AccountState account = NoiroAccount.current();
        if (billing == null || !account.authKey.equals(owner.authKey) || !account.uid.equals(owner.uid)) {
            if (billing != null) billing.close();
            owner = account;
            accountId = "";
            connected = checkingAccount = accountCheckFailed = existingSupporter = purchasing = restoreRequested = false;
            checkedPlayPurchases = false;
            verifying.clear();
            pendingPurchases.clear();
            for (TextView button : buttons.values()) button.setVisibility(View.GONE);
            billing = new PlayBilling(this, this);
            refresh();
        } else if (connected && !purchasing) checkPlayPurchases(false);
    }

    @Override protected void onDestroy() {
        if (billing != null) billing.close();
        billing = null;
        requests.shutdown();
        super.onDestroy();
    }

    private void refresh() {
        notice = R.string.play_supporter_loading;
        if (owner.signedIn() && !checkingAccount) loadIdentity(owner);
        if (connected) {
            billing.loadOffers();
            checkPlayPurchases(false);
        } else billing.connect();
        render();
    }

    private void checkPlayPurchases(boolean requested) {
        if (!current(owner) || purchasing) return;
        restoreRequested |= requested;
        checkedPlayPurchases = false;
        billing.restore();
    }

    private void loadIdentity(AccountState expected) {
        PlayBilling session = billing;
        checkingAccount = true;
        accountCheckFailed = false;
        accountId = "";
        requests.execute(() -> {
            String id = "";
            boolean member = false;
            try {
                JSONObject reply = request("identity", new JSONObject().put("authKey", expected.authKey));
                String supplied = reply.optString("accountId");
                if (supplied.matches("[a-f0-9]{64}") && reply.opt("alreadySupporter") instanceof Boolean) {
                    id = supplied;
                    member = reply.optBoolean("alreadySupporter");
                }
            } catch (Exception unavailable) { /* Use the same safe fallback for transport and account errors. */ }
            String verifiedId = id;
            boolean hasAccess = member;
            runOnUiThread(() -> {
                if (billing != session || !current(expected)) return;
                checkingAccount = false;
                accountId = verifiedId;
                accountCheckFailed = verifiedId.isEmpty();
                if (!accountCheckFailed) existingSupporter = hasAccess;
                render();
            });
        });
    }

    @Override public void onState(PlayBilling.State state) {
        if (billing == null) return;
        switch (state) {
            case CONNECTED:
                connected = true;
                billing.loadOffers();
                checkPlayPurchases(false);
                break;
            case DISCONNECTED:
            case UNAVAILABLE:
                connected = purchasing = restoreRequested = false;
                checkedPlayPurchases = false;
                notice = R.string.play_supporter_error;
                break;
            case CANCELLED:
                purchasing = false;
                notice = R.string.play_supporter_cancelled;
                break;
            case PENDING:
                purchasing = false;
                break;
            case NO_PURCHASE:
                if (restoreRequested) notice = R.string.play_supporter_no_purchase;
                restoreRequested = false;
                break;
            case ERROR:
                purchasing = restoreRequested = false;
                notice = R.string.play_supporter_error;
                break;
            default: break;
        }
        render();
    }

    @Override public void onOffers(List<PlayBilling.Offer> offers) {
        for (TextView button : buttons.values()) button.setVisibility(View.GONE);
        for (PlayBilling.Offer offer : offers) {
            TextView button = buttons.get(offer.id);
            if (button == null) continue;
            int title = offer.id.equals("monthly") ? R.string.play_supporter_monthly
                    : offer.id.equals("yearly") ? R.string.play_supporter_yearly : R.string.play_supporter_lifetime;
            button.setText(String.format(text(title), offer.price));
            button.setVisibility(View.VISIBLE);
        }
        if (notice == R.string.play_supporter_loading || notice == R.string.play_supporter_no_offers)
            notice = offers.isEmpty() ? R.string.play_supporter_no_offers : 0;
        render();
    }

    @Override public void onPurchases(List<PlayBilling.Purchase> purchases, boolean restored) {
        AccountState expected = owner;
        purchasing = false;
        if (!current(expected)) return;
        if (restored) {
            checkedPlayPurchases = true;
            pendingPurchases.clear();
            if (purchases.isEmpty() && (notice == R.string.play_supporter_pending
                    || notice == R.string.play_supporter_pending_retry)) notice = 0;
        }
        for (PlayBilling.Purchase purchase : purchases) {
            String token = purchase.purchaseToken;
            PlayBilling.Purchase checking = verifying.get(token);
            if (purchase.pending) {
                if (checking != null && !checking.pending) continue;
                pendingPurchases.add(token);
                notice = R.string.play_supporter_pending;
            } else {
                pendingPurchases.remove(token);
                notice = R.string.play_supporter_check_purchase;
            }
            if (checking == null) {
                verifying.put(token, purchase);
                verify(expected, billing, purchase);
            } else if (checking.pending && !purchase.pending) {
                // Check the completed receipt after the pending verification returns.
                verifying.put(token, purchase);
            }
        }
        if (!purchases.isEmpty()) restoreRequested = false;
        render();
    }

    private void verify(AccountState expected, PlayBilling session, PlayBilling.Purchase purchase) {
        requests.execute(() -> {
            int result = purchase.pending ? R.string.play_supporter_pending_retry : R.string.play_supporter_restore_failed;
            try {
                if (NoiroAccount.current().owns(expected.authKey, expected.uid)) {
                    JSONObject reply = request("verify", new JSONObject().put("authKey", expected.authKey)
                            .put("productId", purchase.productId).put("purchaseToken", purchase.purchaseToken));
                    switch (reply.optString("status")) {
                        case "active": result = R.string.play_supporter_verified; break;
                        case "pending": result = R.string.play_supporter_pending; break;
                        case "inactive": result = R.string.play_supporter_purchase_inactive; break;
                        default: break;
                    }
                }
            } catch (Exception unavailable) { /* The purchase remains eligible for restoration through Google Play. */ }
            int outcome = result;
            runOnUiThread(() -> {
                if (billing != session || !current(expected)) return;
                String token = purchase.purchaseToken;
                PlayBilling.Purchase latest = verifying.get(token);
                if (latest == null) return;
                if (latest != purchase && outcome != R.string.play_supporter_verified) {
                    verify(expected, session, latest);
                    return;
                }
                verifying.remove(token);
                if (outcome == R.string.play_supporter_pending) pendingPurchases.add(token);
                else if (outcome == R.string.play_supporter_verified || outcome == R.string.play_supporter_purchase_inactive)
                    pendingPurchases.remove(token);
                notice = outcome;
                if (outcome == R.string.play_supporter_verified) {
                    existingSupporter = true;
                    SupporterChecks.start(true, () -> {
                        if (billing == session && current(expected)
                                && notice == R.string.play_supporter_verified && NoiroAccount.ready()) {
                            notice = 0;
                            render();
                        }
                    });
                }
                render();
            });
        });
    }

    private static JSONObject request(String action, JSONObject body) throws AccountHttp.Failure {
        return AccountHttp.call(BuildConfig.NOIRO_ACCOUNT_API_BASE + "play-billing/" + action, body, "");
    }

    private boolean current(AccountState expected) {
        return billing != null && !isFinishing() && NoiroAccount.current().owns(expected.authKey, expected.uid);
    }

    private boolean canBuy() {
        return connected && current(owner) && !accountId.isEmpty() && !checkingAccount
                && checkedPlayPurchases && pendingPurchases.isEmpty() && !existingSupporter && !NoiroAccount.ready()
                && !purchasing && verifying.isEmpty();
    }

    private void plan(String id) {
        TextView button = button("", () -> {
            if (!canBuy()) return;
            purchasing = true;
            billing.launch(id, accountId);
            render();
        });
        button.setVisibility(View.GONE);
        buttons.put(id, button);
    }

    private void manage() {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(PLAY_MANAGE)).setPackage("com.android.vending");
        try { startActivity(intent); }
        catch (ActivityNotFoundException unavailable) {
            notice = R.string.play_supporter_manage_unavailable;
            render();
        }
    }

    private void render() {
        if (content == null) return;
        boolean signedIn = current(owner);
        int accountMessage = !signedIn ? R.string.play_supporter_connect_status
                : checkingAccount ? R.string.play_supporter_identity_check
                : accountCheckFailed ? R.string.play_supporter_identity_failed
                : existingSupporter || NoiroAccount.ready() ? R.string.play_supporter_active : 0;
        show(accountStatus, accountMessage);
        show(playStatus, notice);
        connectAccount.setVisibility(signedIn ? View.GONE : View.VISIBLE);
        restore.setEnabled(signedIn && connected && !purchasing && verifying.isEmpty());
        boolean offerAvailable = canBuy();
        for (TextView button : buttons.values()) button.setEnabled(offerAvailable);
    }

    private void show(TextView view, int message) {
        view.setText(message == 0 ? "" : text(message));
        view.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
    }

    private int px(int amount) { return Math.round(scale * amount); }
    private String text(int resource) { return Ui.string(this, resource); }

    private TextView line(String value, int size, int color) {
        TextView view = TvUi.text(this, scale, size, size >= 40 ? Ui.displaySemibold : Ui.regular, color);
        view.setText(value);
        view.setPadding(0, px(10), 0, px(10));
        content.addView(view);
        return view;
    }

    private TextView button(String value, Runnable action) {
        TextView view = TvUi.button(this, scale, value, ignored -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = px(12);
        content.addView(view, params);
        return view;
    }
}
