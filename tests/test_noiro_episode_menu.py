"""Exercise the episode watch actions used by the long-press popover."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


class EpisodeMenuTests(unittest.TestCase):
    def test_long_press_uses_episode_watch_state(self):
        root = Path(__file__).resolve().parents[1]
        launcher = root / "launcher-ui/app/src/tv/noiro/launcher"
        source = (launcher / "EpisodeWatched.java").read_text()
        start = source.index('    void addWatchActions(')
        end = source.index('    static void confirmInWeTrakr(', start)
        self.assertNotIn("Choose streams", source[source.index("    void bind("):end])
        java = Path(os.environ["JAVA_HOME"]) / "bin"
        with tempfile.TemporaryDirectory() as tmp:
            harness = Path(tmp) / "EpisodeMenuHarness.java"
            harness.write_text(r'''
package tv.noiro.launcher;
import java.util.*;
public class EpisodeMenuHarness {
    static final int EPISODE = 10002;
    boolean episodeSeen;
    String marked;
    List<String> menu(int key) {
        List<String> labels = new ArrayList<>();
        currentActions = new ArrayList<>();
        addWatchActions(key / 10000, key % 10000, labels, currentActions);
        return labels;
    }
''' + source[start:end] + r'''
    List<Runnable> currentActions;
    static class Ui { static String tr(String pt, String en) { return en; } }
    boolean watched(int key) { return episodeSeen; }
    void mark(int key, boolean through, boolean on) { marked = key + ":" + through + ":" + on; }
    static void check(boolean ok) { if (!ok) throw new AssertionError("unexpected episode watch action"); }
    public static void main(String[] args) {
        EpisodeMenuHarness menu = new EpisodeMenuHarness();
        List<String> first = List.of("Mark as watched");
        check(menu.menu(10001).equals(first) && menu.menu(20001).equals(first));
        check(menu.menu(EPISODE).equals(List.of("Mark as watched", "Mark to here as watched")));
        menu.currentActions.get(0).run();
        check(menu.marked.equals("10002:false:true"));
        menu.currentActions.get(1).run();
        check(menu.marked.equals("10002:true:true"));
        menu.episodeSeen = true;
        check(menu.menu(10001).equals(List.of("Mark as unwatched")));
        check(menu.menu(EPISODE).equals(List.of("Mark as unwatched", "Mark to here as unwatched")));
        menu.currentActions.get(0).run();
        check(menu.marked.equals("10002:false:false"));
        menu.currentActions.get(1).run();
        check(menu.marked.equals("10002:true:false"));
    }
}
''')
            subprocess.run([str(java / "javac"), "-d", tmp, str(launcher / "EpisodeRange.java"), str(harness)], check=True)
            subprocess.run([str(java / "java"), "-cp", tmp, "tv.noiro.launcher.EpisodeMenuHarness"], check=True)

    def test_watch_and_undo_persist_the_exact_selected_episode_range(self):
        root = Path(__file__).resolve().parents[1]
        launcher = root / "launcher-ui/app/src/tv/noiro/launcher"
        source = (launcher / "EpisodeWatched.java").read_text()
        mark = source[source.index('    private void mark('):]
        java = Path(os.environ["JAVA_HOME"]) / "bin"
        with tempfile.TemporaryDirectory() as tmp:
            harness = Path(tmp) / "EpisodeMarkHarness.java"
            harness.write_text(r'''
package tv.noiro.launcher;
import java.util.*;
import java.util.concurrent.*;
public class EpisodeMarkHarness {
    final EpisodeWatchedRoster roster = season -> List.of(1, 10001, 10002, 10003, 20001);
    final Owner owner = new Owner();
    final Activity activity = new Activity();
    final Set<Integer> savedKeys = new HashSet<>();
    List<Integer> changedKeys;
    Runnable changed;
    static CountDownLatch shown;
    static String result;
    String viewer = "main";
    boolean busy, disconnected = true, refreshed, syncCalled;
    interface EpisodeWatchedRoster { List<Integer> load(int season); }
    static class Owner { boolean signedIn() { return true; } }
    static class Activity { void runOnUiThread(Runnable work) { work.run(); } }
    static class Ui {
        static String tr(String pt, String en) { return en; }
        static String string(Activity activity, int result) { return "queue result " + result; }
    }
    static class R { static class string {
        static final int episode_watch_sync_queued = 1, episode_watch_sync_disconnected = 2, episode_watch_sync_queue_failed = 3;
    }}
    static class NoiroAccount { static boolean ready() { return true; } }
    static class UpNext {
        static final Set<String> watched = new HashSet<>();
        static boolean updateEpisodeWatchMarks(Activity activity, Owner owner, String viewer, List<String> videos, boolean on) {
            check(viewer.equals("main"));
            if (on) watched.addAll(videos);
            else watched.removeAll(videos);
            return true;
        }
    }
    static class WeTrakrSync {
        enum EnqueueResult { QUEUED, NOT_CONNECTED, QUEUE_FAILED }
        static String client = "";
        static List<String> queued = new ArrayList<>();
        static String clientId(Activity activity, Owner owner) { return client; }
        static EnqueueResult enqueueEpisode(Activity activity, Owner owner, String video, boolean watched) {
            check(watched);
            queued.add(video);
            return EnqueueResult.QUEUED;
        }
    }
    static class AccountHttp {
        static class Failure extends Exception { final String code; Failure(String code) { this.code = code; } }
    }
    static class android { static class util { static class Log {
        static void w(String tag, String message) {}
    }}}
    static class Toast {
        static final int LENGTH_SHORT = 0, LENGTH_LONG = 1;
        String message;
        int length;
        static Toast makeText(Activity activity, String message, int length) {
            Toast toast = new Toast(); toast.message = message; toast.length = length; return toast;
        }
        void show() { if (length == LENGTH_LONG) { result = message; shown.countDown(); } }
    }
    boolean current() { return true; }
    String videoId(int key) { return "tt12345:" + key / 10000 + ":" + key % 10000; }
    boolean save(List<Integer> keys, boolean seen) {
        changedKeys = List.copyOf(keys);
        if (seen) savedKeys.addAll(keys);
        else savedKeys.removeAll(keys);
        return true;
    }
    Object seriesRequest() { return new Object(); }
    void confirmInWeTrakr(Owner owner, Object request, List<Integer> keys) throws AccountHttp.Failure {
        check(savedKeys.containsAll(keys));
        syncCalled = true;
        if (disconnected) throw new AccountHttp.Failure("wetrakr_connect_required");
    }
    void refresh() { refreshed = true; }
    static void check(boolean ok) { if (!ok) throw new AssertionError("incorrect episode mark result"); }
    void runMark(int episode, boolean through, boolean on) throws Exception {
        shown = new CountDownLatch(1);
        refreshed = syncCalled = false;
        mark(episode, through, on);
        check(shown.await(5, TimeUnit.SECONDS) && refreshed && !busy);
    }
    public static void main(String[] args) throws Exception {
        EpisodeMarkHarness marks = new EpisodeMarkHarness();
        marks.runMark(10002, false, true);
        check(marks.savedKeys.equals(Set.of(10002)) && marks.syncCalled);
        check(result.equals("Saved on this TV. Reconnect WeTrakr on Noiro.tv."));
        marks.disconnected = false;
        marks.runMark(10002, true, true);
        check(marks.savedKeys.equals(Set.of(10001, 10002)) && marks.syncCalled && result.endsWith(" · WeTrakr"));
        marks.savedKeys.addAll(Set.of(1, 10003, 20001));
        for (int key : marks.savedKeys) UpNext.watched.add(marks.videoId(key));
        marks.runMark(10002, false, false);
        check(marks.changedKeys.equals(List.of(10002)) && !marks.syncCalled);
        check(!UpNext.watched.contains(marks.videoId(10002)) && UpNext.watched.contains(marks.videoId(10001)));
        marks.runMark(10002, true, false);
        check(marks.changedKeys.equals(List.of(10001, 10002)) && !marks.syncCalled);
        check(marks.savedKeys.equals(Set.of(1, 10003, 20001)) && result.equals("Episodes marked unwatched: 2 · on this TV"));
        check(UpNext.watched.equals(Set.of(marks.videoId(1), marks.videoId(10003), marks.videoId(20001))));
        marks.viewer = "named-viewer";
        marks.runMark(10003, false, true);
        check(marks.savedKeys.contains(10003) && !marks.syncCalled && result.endsWith(" · on this TV"));

        EpisodeMarkHarness feed = new EpisodeMarkHarness();
        boolean[] feedUpdated = { false };
        feed.changed = () -> {
            check(!feed.syncCalled);
            check(UpNext.watched.contains(feed.videoId(10001)) && UpNext.watched.contains(feed.videoId(10002)));
            feedUpdated[0] = true;
        };
        feed.runMark(10002, true, true);
        check(feedUpdated[0] && feed.syncCalled && result.equals("Saved on this TV. Reconnect WeTrakr on Noiro.tv."));
        WeTrakrSync.client = "paired";
        feedUpdated[0] = false;
        feed.runMark(10002, true, true);
        check(feedUpdated[0] && !feed.syncCalled && result.equals("queue result 1"));
        check(WeTrakrSync.queued.equals(List.of(feed.videoId(10001), feed.videoId(10002))));
        feedUpdated[0] = false;
        feed.changed = () -> {
            check(!UpNext.watched.contains(feed.videoId(10001)) && !UpNext.watched.contains(feed.videoId(10002)));
            feedUpdated[0] = true;
        };
        feed.runMark(10002, true, false);
        check(feedUpdated[0] && !feed.syncCalled && WeTrakrSync.queued.size() == 2);
    }
''' + mark)
            subprocess.run([str(java / "javac"), "-d", tmp, str(launcher / "EpisodeRange.java"), str(harness)], check=True)
            subprocess.run([str(java / "java"), "-cp", tmp, "tv.noiro.launcher.EpisodeMarkHarness"], check=True)
