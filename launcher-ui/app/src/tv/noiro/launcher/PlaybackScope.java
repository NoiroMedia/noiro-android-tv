package tv.noiro.launcher;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.UUID;

/** Keeps a resume point with the account and viewer who opened it. */
final class PlaybackScope {
    private static final String PROCESS_NONCE = UUID.randomUUID().toString();
    final AccountState owner;
    final String viewer;
    final long positionMs;
    final double percent;

    private PlaybackScope(AccountState owner, String viewer, long positionMs, double percent) {
        this.owner = owner;
        this.viewer = viewer;
        this.positionMs = positionMs;
        this.percent = percent;
    }

    static String resumeBinding(AccountState owner, String viewer) {
        // Only an opaque process-bound value travels in the intent.
        try {
            String scope = PROCESS_NONCE + "\n" + owner.uid + "\n" + owner.authKey + "\n" + viewer;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static PlaybackScope open(AccountState owner, String viewer, String binding, long positionMs, double percent) {
        if (!owner.signedIn()) return null;
        if (binding == null) return new PlaybackScope(owner, viewer, 0, 0);
        if (!resumeBinding(owner, viewer).equals(binding)) return null;
        double resumePercent = Double.isFinite(percent) ? Math.max(0, Math.min(100, percent)) : 0;
        return new PlaybackScope(owner, viewer, Math.max(0, positionMs), resumePercent);
    }

    boolean current(AccountState currentOwner, String currentViewer) {
        return currentOwner.owns(owner.authKey, owner.uid) && viewer.equals(currentViewer);
    }
}
