package tv.noiro.launcher;

/** A native Noiro identity. These credentials must never be used as a Stremio session. */
final class NoiroIdentityState {
    static final NoiroIdentityState EMPTY = new NoiroIdentityState("", "", "", "", "", 0);
    final String token, userId, email, username, displayName;
    final long expiresAt;

    NoiroIdentityState(String token, String userId, String email, String username, String displayName, long expiresAt) {
        this.token = value(token); this.userId = value(userId); this.email = value(email);
        this.username = value(username); this.displayName = value(displayName); this.expiresAt = expiresAt;
    }

    private static String value(String value) { return value == null ? "" : value; }

    boolean valid(long nowSeconds) {
        return token.matches("nna1_[A-Za-z0-9_-]{43}") && userId.matches("[A-Za-z0-9_-]{1,128}")
                && email.length() <= 254 && email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
                && !email.toLowerCase(java.util.Locale.ROOT).endsWith("@identity.noiro.invalid")
                && username.length() <= 128 && displayName.length() <= 256
                && nowSeconds >= 0 && expiresAt > nowSeconds
                && expiresAt - nowSeconds <= 31L * 24 * 60 * 60;
    }

    boolean present() { return !token.isEmpty() && !userId.isEmpty(); }

    boolean sameSession(NoiroIdentityState other) {
        return other != null && present() && token.equals(other.token) && userId.equals(other.userId);
    }
}
