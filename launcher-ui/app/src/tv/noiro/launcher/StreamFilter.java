package tv.noiro.launcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Local filtering of the display metadata already returned by the viewer's add-ons. */
final class StreamFilter {
    static final int TERM_INPUT_LIMIT = 160;
    private static final Pattern SEPARATORS = Pattern.compile("[\\s._-]+");
    static final ReleaseQuality.Playback ADVERTISED = (height, codec, range) -> true;

    enum Resolution {
        ANY(""), HD("720p"), FULL_HD("1080p"), UHD("2160p");

        private final ReleaseQuality minimum;

        Resolution(String minimum) {
            this.minimum = minimum.isEmpty() ? null : ReleaseQuality.parse(minimum, "", "", ADVERTISED);
        }

        static Resolution stored(String value) {
            for (Resolution resolution : values()) {
                if (resolution.name().equals(value)) return resolution;
            }
            return ANY;
        }
    }

    static final StreamFilter ALL = new StreamFilter(Resolution.ANY, "", "");

    final Resolution resolution;
    final String includedText, excludedText;
    private final List<String> included, excluded;

    StreamFilter(Resolution resolution, String included, String excluded) {
        this.resolution = resolution;
        includedText = bounded(included);
        excludedText = bounded(excluded);
        this.included = terms(includedText);
        this.excluded = terms(excludedText);
    }

    boolean active() {
        return resolution != Resolution.ANY || !included.isEmpty() || !excluded.isEmpty();
    }

    boolean hasTerms(boolean include) { return !(include ? included : excluded).isEmpty(); }

    boolean matches(String displayedMetadata, ReleaseQuality advertised) {
        ReleaseQuality minimum = resolution.minimum;
        if (minimum != null && (advertised == null || advertised.compareTo(minimum) < 0)) return false;
        if (included.isEmpty() && excluded.isEmpty()) return true;
        String value = normalize(displayedMetadata);
        for (String term : excluded) if (value.contains(term)) return false;
        if (included.isEmpty()) return true;
        for (String term : included) if (value.contains(term)) return true;
        return false;
    }

    private static String bounded(String value) {
        return value == null ? "" : value.substring(0, Math.min(value.length(), TERM_INPUT_LIMIT)).trim();
    }

    private static List<String> terms(String value) {
        List<String> terms = new ArrayList<>();
        for (String item : value.split(",")) {
            String term = normalize(item);
            if (!term.isEmpty()) terms.add(term);
        }
        return terms;
    }

    private static String normalize(String value) {
        return SEPARATORS.matcher(value.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
    }
}
