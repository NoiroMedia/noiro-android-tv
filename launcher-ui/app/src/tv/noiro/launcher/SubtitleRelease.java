package tv.noiro.launcher;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Compares the release details available in stream filenames and add-on subtitle labels. */
final class SubtitleRelease {
    private static final Pattern EXTENSION = Pattern.compile("\\.(?:mkv|mp4|avi|m4v|srt|vtt|ass|ssa)$");
    private static final Pattern SOURCE = Pattern.compile("\\b(uhd[ ._-]*blu[ ._-]*ray|blu[ ._-]*ray|bd[ ._-]*rip|br[ ._-]*rip|web[ ._-]*dl|web[ ._-]*rip|hdtv|dvd[ ._-]*rip|remux)\\b");
    private static final Pattern RESOLUTION = Pattern.compile("\\b(480|576|720|1080|1440|2160|4320)[pi]\\b");
    private static final Pattern CODEC = Pattern.compile("\\b(?:(?:x|h[ ._-]*)(26[45])|(hevc|avc|av1|xvid))\\b");
    private static final Pattern RATE = Pattern.compile("\\b(23(?:[.,]97[6]?)?|24|25|29(?:[.,]97)?|30|48|50|59(?:[.,]94)?|60)[ ._-]*fps\\b");
    private static final Pattern EDITION = Pattern.compile("\\b(extended|theatrical|directors?[ ._'-]*cut|unrated|uncut|imax)\\b");
    private static final Pattern GROUP = Pattern.compile("-([a-z0-9]+)(?=\\b|_)");
    private static final Pattern NON_GROUP = Pattern.compile("(?:(?:x|h)26[45]|av[1c]|hevc|xvid|dts|aac|ac3|eac3|ddp?\\d*|ma|hdr\\d*|dv|sdr|10bit|8bit|dl|rip|proper|repack|hi|sdh|cc|und|[0-9]+[pif]?(?:fps)?|[a-z]{2})");
    private static final Pattern PRIVATE_LINK = Pattern.compile("(?i)https?://\\S+");

    final String name, source, resolution, codec, rate, edition, group;

    SubtitleRelease(String filename, String metadata, float measuredRate) {
        String file = clean(filename);
        String info = clean(metadata);
        name = EXTENSION.matcher(file).replaceFirst("").replaceAll("[^a-z0-9]+", " ").trim();
        source = source(first(SOURCE, file, info));
        resolution = first(RESOLUTION, file, info);
        String encoding = first(CODEC, file, info);
        codec = encoding.equals("hevc") ? "265" : encoding.equals("avc") ? "264" : encoding;
        String fps = first(RATE, file, info);
        int rateFromVideo = Math.round(measuredRate * 1000);
        rate = !fps.isEmpty() ? rate(Math.round(Float.parseFloat(fps.replace(',', '.')) * 1000))
                : rateFromVideo >= 23000 && rateFromVideo <= 60000 ? rate(rateFromVideo) : "";
        edition = first(EDITION, file, info).replaceAll("[^a-z]", "").replace("directorscut", "directorcut");
        String fileGroup = group(file);
        group = fileGroup.isEmpty() ? group(info) : fileGroup;
    }

    private static String clean(String value) {
        return PRIVATE_LINK.matcher(value).replaceAll("").trim().toLowerCase(Locale.ROOT).replace('_', '.');
    }

    private static String first(Pattern pattern, String file, String info) {
        Matcher match = pattern.matcher(file);
        if (!match.find()) {
            match = pattern.matcher(info);
            if (!match.find()) return "";
        }
        String value = match.group(1);
        return value == null ? match.group(2) : value;
    }

    private static String source(String value) {
        String normalized = value.replaceAll("[^a-z]", "");
        return normalized.equals("bdrip") || normalized.equals("brrip") || normalized.equals("uhdbluray")
                || normalized.equals("remux") ? "bluray" : normalized;
    }

    private static String rate(int milli) {
        int rounded = Math.round(milli / 1000f);
        return Math.abs(milli - rounded * 1000) <= 4 ? Integer.toString(rounded) : Integer.toString(milli);
    }

    private static String group(String value) {
        // Release groups usually follow the last technical tag, e.g. BluRay.x265-GROUP.
        String release = EXTENSION.matcher(value).replaceFirst("");
        int endsAt = 0;
        for (Pattern tag : new Pattern[]{SOURCE, RESOLUTION, CODEC, RATE, EDITION}) {
            Matcher found = tag.matcher(release);
            while (found.find()) endsAt = Math.max(endsAt, found.end());
        }
        if (endsAt == 0) return "";
        Matcher group = GROUP.matcher(release.substring(endsAt));
        String candidate = "";
        while (group.find()) {
            String word = group.group(1);
            if (!NON_GROUP.matcher(word).matches() && SubtitleSelection.normalize(word).isEmpty()) candidate = word;
        }
        return candidate;
    }

    private static int match(String expected, String candidate, int bonus, int conflict) {
        if (expected.isEmpty() || candidate.isEmpty()) return 0;
        return expected.equals(candidate) ? bonus : -conflict;
    }

    int score(SubtitleRelease subtitle) {
        boolean exactName = name.length() >= 12 && (name.equals(subtitle.name)
                || (" " + subtitle.name + " ").contains(" " + name + " "));
        return (exactName ? 120 : 0)
                + match(rate, subtitle.rate, 45, 180)
                + match(edition, subtitle.edition, 32, 125)
                + match(group, subtitle.group, 55, 23)
                + match(source, subtitle.source, 30, 47)
                + match(resolution, subtitle.resolution, 12, 8)
                + match(codec, subtitle.codec, 8, 5);
    }

    boolean timingConflict(SubtitleRelease subtitle) {
        return match(rate, subtitle.rate, 0, 1) < 0 || match(edition, subtitle.edition, 0, 1) < 0;
    }

    String family() {
        return group.isEmpty() ? "" : String.join("/", source, rate, edition, group);
    }
}
