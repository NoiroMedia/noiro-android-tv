package tv.noiro.launcher;

import java.util.List;

/** UI-facing Play transport shared by the Play implementation and other build variants. */
interface PlayBillingContract extends AutoCloseable {
    enum State {
        CONNECTING, CONNECTED, DISCONNECTED, UNAVAILABLE, LOADING,
        LAUNCHING, CANCELLED, PENDING, NO_PURCHASE, ERROR
    }

    final class Offer {
        final String id, price;
        Offer(String id, String price) {
            this.id = id;
            this.price = price;
        }
    }

    final class Purchase {
        final String productId, purchaseToken;
        final boolean pending;
        Purchase(String productId, String purchaseToken, boolean pending) {
            this.productId = productId;
            this.purchaseToken = purchaseToken;
            this.pending = pending;
        }
    }

    interface Listener {
        default void onState(State state) {}
        default void onOffers(List<Offer> offers) {}
        // Pending and completed records both go to the server for verification.
        default void onPurchases(List<Purchase> purchases, boolean restored) {}
    }

    void connect();
    void loadOffers();
    void launch(String offerId, String obfuscatedAccountId);
    void restore();
    @Override void close();
}
