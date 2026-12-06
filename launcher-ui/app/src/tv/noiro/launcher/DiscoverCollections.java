package tv.noiro.launcher;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Catalog filters available through the app's existing metadata providers. */
final class DiscoverCollections {
    static final List<String> LANGUAGES = Collections.unmodifiableList(
            Arrays.asList("bs", "en", "es", "fr", "de", "hi", "ja", "ko", "pt", "tr"));
    static final List<String> COUNTRIES = Collections.unmodifiableList(
            Arrays.asList("AU", "BA", "BR", "FR", "GB", "IN", "JP", "KR", "TR", "US"));

    private DiscoverCollections() {}

    static String tmdbParams(boolean byLanguage, String code, int page) {
        List<String> choices = byLanguage ? LANGUAGES : COUNTRIES;
        if (!choices.contains(code) || page < 1 || page > 500) throw new IllegalArgumentException("Invalid catalog selection");
        return (byLanguage ? "&with_original_language=" : "&with_origin_country=") + code
                + "&sort_by=popularity.desc&page=" + page;
    }
}
