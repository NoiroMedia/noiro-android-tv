package tv.noiro.launcher;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.util.regex.Pattern;

/** Identity, PIN and retry rules for this TV's restricted profile. */
final class KidsProfilePolicy {
    static final int ENTRY_LIMIT = 100;
    static final int NAME_LIMIT = 160;
    static final int SALT_BYTES = 16;
    static final int HASH_BYTES = 32;
    static final int PIN_ITERATIONS = 600_000;
    private static final Pattern URI = Pattern.compile("(?i)\\b(?:[a-z][a-z0-9+.-]*://|magnet:|https?:|www\\.)");

    private KidsProfilePolicy() {}

    static final class Entry {
        final String type, videoId, name;

        private Entry(String type, String videoId, String name) {
            this.type = type;
            this.videoId = videoId;
            this.name = name;
        }
    }

    static String videoId(String type, String video) {
        if (video == null || video.length() > 32) return null;
        String[] parts = video.split(":", -1);
        if (!UpNextPolicy.valid(type, parts[0], video)) return null;
        if (parts.length == 1) return video;
        return parts[0] + ":" + Integer.parseInt(parts[1]) + ":" + Integer.parseInt(parts[2]);
    }

    static Entry entry(String type, String video, String name) {
        String id = videoId(type, video);
        String title = name == null ? "" : name.trim();
        if (id == null || title.isEmpty() || title.length() > NAME_LIMIT
                || title.chars().anyMatch(Character::isISOControl) || URI.matcher(title).find()) return null;
        return new Entry(type, id, title);
    }

    static boolean validPin(char[] pin) {
        if (pin == null || pin.length < 4 || pin.length > 8) return false;
        for (char digit : pin) if (digit < '0' || digit > '9') return false;
        return true;
    }

    static byte[] derivePin(char[] pin, byte[] salt) throws GeneralSecurityException {
        if (!validPin(pin) || salt.length != SALT_BYTES) throw new GeneralSecurityException("Invalid PIN verifier input");
        PBEKeySpec spec = new PBEKeySpec(pin, salt, PIN_ITERATIONS, HASH_BYTES * 8);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    static final class Retry {
        private static final int MAX_FAILURES = 15;
        static final Retry NONE = new Retry(0, 0, 0, -1);

        final int failures, boot;
        final long wall, elapsed;

        Retry(int failures, long wall, long elapsed, int boot) {
            if (failures < 0 || failures > MAX_FAILURES || wall < 0 || elapsed < 0 || boot < -1)
                throw new IllegalArgumentException("Invalid PIN retry state");
            this.failures = failures;
            this.wall = wall;
            this.elapsed = elapsed;
            this.boot = boot;
        }

        Retry rejected(long nowWall, long nowElapsed, int nowBoot) {
            return new Retry(Math.min(MAX_FAILURES, failures + 1), nowWall, nowElapsed, nowBoot);
        }

        long remaining(long nowWall, long nowElapsed, int nowBoot) {
            long duration = failures >= 10 ? 300_000 : failures >= 5 ? 30_000 : 0;
            if (duration == 0) return 0;
            if (boot >= 0 && boot == nowBoot)
                return left(duration, elapsed, nowElapsed);
            long wallRemaining = left(duration, wall, nowWall);
            if (boot < 0 && nowBoot < 0 && nowElapsed >= elapsed)
                return Math.max(wallRemaining, left(duration, elapsed, nowElapsed));
            // A restarted TV cannot bypass a pending delay by moving its wall clock forward.
            return Math.max(wallRemaining, left(duration, 0, nowElapsed));
        }

        private static long left(long duration, long start, long now) {
            return now < start ? duration : Math.max(0, duration - (now - start));
        }
    }
}
