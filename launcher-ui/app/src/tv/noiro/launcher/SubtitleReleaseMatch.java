package tv.noiro.launcher;

/** A title, subtitle language or result order does not identify a particular video cut. */
final class SubtitleReleaseMatch {
    static boolean sameVideo(String playingHash, String subtitleVideoHash) {
        return playingHash != null && playingHash.matches("[a-fA-F0-9]{16}")
                && !playingHash.equals("0000000000000000") && playingHash.equalsIgnoreCase(subtitleVideoHash);
    }
}
