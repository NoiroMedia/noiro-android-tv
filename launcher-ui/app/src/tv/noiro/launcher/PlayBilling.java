package tv.noiro.launcher;

import android.app.Activity;

/** Other distribution channels never bind to Google Play Billing. */
final class PlayBilling implements PlayBillingContract {
    private final Activity activity;
    private final Listener listener;
    private volatile boolean closed;

    PlayBilling(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
    }

    @Override public void connect() { unavailable(); }
    @Override public void loadOffers() { unavailable(); }
    @Override public void launch(String offerId, String obfuscatedAccountId) { unavailable(); }
    @Override public void restore() { unavailable(); }
    @Override public void close() { closed = true; }

    private void unavailable() {
        activity.runOnUiThread(() -> {
            if (!closed && !activity.isFinishing() && !activity.isDestroyed()) listener.onState(State.UNAVAILABLE);
        });
    }
}
