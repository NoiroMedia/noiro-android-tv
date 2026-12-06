package tv.noiro.launcher;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

/** A coordinate uses the same episode bounds as the playback pointers. */
final class EpisodeRange {
    static int key(int season, int episode) {
        if (season < 0 || season > 999 || episode < 1 || episode > 9999) throw new IllegalArgumentException();
        return season * 10000 + episode;
    }
    static List<Integer> through(Collection<Integer> roster, int target) {
        TreeSet<Integer> selected = new TreeSet<>();
        for (int key : roster) {
            if (key <= target && (key < 10000) == (target < 10000)) selected.add(key);
        }
        if (!selected.contains(target)) throw new IllegalArgumentException("Missing selected episode");
        return new ArrayList<>(selected);
    }
}
