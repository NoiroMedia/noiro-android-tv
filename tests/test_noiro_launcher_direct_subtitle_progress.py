"""Verify the launcher's progressive subtitle polling with a fixture transport."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class DirectSubtitleProgressTests(unittest.TestCase):
    def test_valid_partial_cues_arrive_before_completed_track(self):
        java = Path(os.environ['JAVA_HOME']) / 'bin'
        src = ROOT / 'launcher-ui/app/src/tv/noiro/launcher'
        with tempfile.TemporaryDirectory() as tmp:
            files = {
                'org/json/JSONObject.java': '''package org.json;
import java.util.HashMap;
public class JSONObject {
    private final HashMap<String, Object> values = new HashMap<>();
    public JSONObject put(String key, Object value) { values.put(key, value); return this; }
    public String getString(String key) { return (String) values.get(key); }
    public String optString(String key) { return (String) values.getOrDefault(key, ""); }
    public JSONArray getJSONArray(String key) { return (JSONArray) values.get(key); }
    public boolean has(String key) { return values.containsKey(key); }
}''',
                'org/json/JSONArray.java': '''package org.json;
public class JSONArray {
    public int length() { return 0; }
    public String getString(int index) { throw new IndexOutOfBoundsException(); }
}''',
                'ProgressFixture.java': r'''package tv.noiro.launcher;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

class AccountState {}
class SubtitleSelection {
    static String normalize(String language) { return language; }
}
class AccountHttp {
    static class Failure extends Exception {
        final String code;
        Failure(String code) { super(code); this.code = code; }
    }
}
class EmbeddedSubtitleReader {
    static class Result {
        final List<TimedSubtitles.Cue> cues;
        final String language;
        Result(List<TimedSubtitles.Cue> cues, String language) { this.cues = cues; this.language = language; }
    }
}
class NoiroAccount {
    static final String JOB = "a".repeat(64) + "." + "b".repeat(64);
    static int reads, requests, starts, throttledReads;
    static boolean progressive = true;
    static boolean allowed = true, revokeOnStatus, throttleAfterPartial;
    static String completeSrt = ProgressFixture.TRACK;
    static JSONObject subtitleRequest(String url, JSONObject payload, AccountState account, BooleanSupplier permitted)
            throws AccountHttp.Failure {
        if (!permitted.getAsBoolean()) throw new AssertionError("Unapproved subtitle request");
        requests++;
        if (payload == null && revokeOnStatus) allowed = false;
        if (payload != null) {
            starts++;
            return new JSONObject().put("job", JOB).put("state", "queued");
        }
        if (!url.endsWith("?job=" + JOB + (progressive ? "&partial=1" : ""))) {
            throw new AssertionError("Incorrect status URL");
        }
        if (progressive && ++reads == 1) return new JSONObject().put("state", "running")
                .put("partialSrt", ProgressFixture.CUE_TWO.replace("first translated", "mistranslated")
                        .replace("00:00:04,000", "00:00:04,005"));
        if (progressive && reads == 2) return new JSONObject().put("state", "running")
                .put("partialSrt", ProgressFixture.CUE_TWO);
        if (throttleAfterPartial && reads == 3) {
            throttledReads++;
            throw new AccountHttp.Failure("rate_limited");
        }
        return new JSONObject().put("state", "complete").put("srt", completeSrt);
    }
}
public class ProgressFixture {
    static final String CUE_ONE = "1\n00:00:01,000 --> 00:00:02,000\nsecond translated\n\n";
    static final String CUE_TWO = "2\n00:00:04,000 --> 00:00:05,000\nfirst translated\n\n";
    static final String TRACK = CUE_ONE + CUE_TWO;

    private static void require(boolean condition) { if (!condition) throw new AssertionError(); }

    private static EmbeddedSubtitleReader.Result window(int first, int count) {
        var cues = new ArrayList<TimedSubtitles.Cue>();
        for (int i = first; i < first + count; i++) cues.add(new TimedSubtitles.Cue(i * 1000, i * 1000 + 500, "Cue " + i));
        return new EmbeddedSubtitleReader.Result(cues, "en");
    }

    private static void verifyPreviewQueue() throws Exception {
        var wake = new CountDownLatch(1);
        var jobs = new LinkedBlockingQueue<EmbeddedSubtitleReader.Result>();
        try (var queue = new SubtitlePreviewQueue(window -> {
            jobs.add(window);
            try { wake.await(); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
        })) {
            queue.add(window(0, 4));
            var first = jobs.poll(2, TimeUnit.SECONDS);
            require(first != null && first.cues.size() == 4);
            for (int i = 4; i < 84; i += 16) queue.add(window(i, 16));
            wake.countDown();
            var second = jobs.poll(2, TimeUnit.SECONDS);
            require(second != null && second.cues.size() == 64 && second.cues.get(0).start == 4_000);
            require(jobs.poll(300, TimeUnit.MILLISECONDS) == null);
        }
    }

    public static void main(String[] args) throws Exception {
        verifyPreviewQueue();
        var account = new AccountState();
        try {
            DirectSubtitles.translatePreview(account, "tt1234567", TRACK, "en", "hr", () -> false,
                    cues -> { throw new AssertionError("Unapproved preview"); });
            throw new AssertionError("No translation without consent");
        } catch (InterruptedException expected) {
            require(NoiroAccount.requests == 0);
        }
        NoiroAccount.revokeOnStatus = true;
        try {
            DirectSubtitles.translatePreview(account, "tt1234567", TRACK, "en", "hr", () -> NoiroAccount.allowed,
                    cues -> { throw new AssertionError("Consent revoked"); });
            throw new AssertionError("No results after revocation");
        } catch (InterruptedException expected) {
            require(NoiroAccount.requests == 2);
        }
        NoiroAccount.allowed = true;
        NoiroAccount.revokeOnStatus = false;
        NoiroAccount.reads = 0;
        NoiroAccount.throttleAfterPartial = true;
        int previousStarts = NoiroAccount.starts;
        var progress = new ArrayList<String>();
        var snapshots = new ArrayList<List<TimedSubtitles.Cue>>();
        var finalCues = DirectSubtitles.translate(account, "tt1234567", TRACK, "en", "hr", () -> true,
                progress::add, cues -> {
                    require(NoiroAccount.reads == 2);
                    snapshots.add(cues);
                });
        require(snapshots.size() == 1 && snapshots.get(0).size() == 1);
        require(TimedSubtitles.at(snapshots.get(0), 4500).equals("first translated"));
        require(progress.contains("Noiro AI · 1/2"));
        require(finalCues.size() == 2);
        require(NoiroAccount.starts == previousStarts + 1 && NoiroAccount.throttledReads == 1);
        NoiroAccount.throttleAfterPartial = false;
        NoiroAccount.progressive = false;
        require(DirectSubtitles.translate(account, "tt1234567", TRACK, "en", "hr", () -> true, progress::add, null).size() == 2);
        require(!DirectSubtitles.matchesSourceTimings(snapshots.get(0), finalCues));
        require(!DirectSubtitles.matchesSourceTimings(finalCues, List.of(finalCues.get(0), finalCues.get(0))));

        NoiroAccount.progressive = true;
        NoiroAccount.reads = 3;
        require(DirectSubtitles.translatePreview(account, "tt1234567", TRACK, "en", "hr", () -> true, snapshots::add).size() == 2);
        NoiroAccount.completeSrt = TRACK.replace("00:00:04,000", "00:00:04,005");
        try {
            DirectSubtitles.translatePreview(account, "tt1234567", TRACK, "en", "hr", () -> true, snapshots::add);
            throw new AssertionError("A preview must preserve the embedded timestamps");
        } catch (AccountHttp.Failure invalid) {
            require(invalid.getMessage().equals("invalid_source_subtitle"));
        }
    }
}''',
            }
            paths = []
            for name, source in files.items():
                path = Path(tmp) / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(source, encoding='utf-8')
                paths.append(str(path))
            subprocess.run([str(java / 'javac'), '-encoding', 'UTF-8', '-d', tmp, *paths,
                            str(src / 'DirectSubtitles.java'), str(src / 'TimedSubtitles.java'),
                            str(src / 'SubtitlePreviewQueue.java')], check=True)
            subprocess.run([str(java / 'java'), '-cp', tmp, 'tv.noiro.launcher.ProgressFixture'], check=True)

    def test_busy_banner_expires_or_clears_without_discarding_preview(self):
        java = Path(os.environ['JAVA_HOME']) / 'bin'
        player = (ROOT / 'launcher-ui/app/src/tv/noiro/launcher/NoiroPlayerActivity.java').read_text()
        start = player.index('    private void failDirectSubtitles(')
        end = player.index('    private void showSubtitleProgress(', start)
        with tempfile.TemporaryDirectory() as tmp:
            harness = Path(tmp) / 'SubtitleBannerFixture.java'
            harness.write_text('''import java.util.ArrayList;

public class SubtitleBannerFixture {
    static class View { static final int VISIBLE = 0, GONE = 8; }
    static class Banner {
        int visibility = View.GONE;
        String text = "";
        void setVisibility(int value) { visibility = value; }
        void setText(String value) { text = value; }
        CharSequence getText() { return text; }
    }
    static class Handler {
        final ArrayList<Runnable> tasks = new ArrayList<>();
        void postDelayed(Runnable task, long delayMs) {
            require(delayMs > 0 && delayMs <= 5_000);
            tasks.add(task);
        }
        void advance() {
            new ArrayList<>(tasks).forEach(Runnable::run);
            tasks.clear();
        }
    }
    static class SubtitleProgress { boolean started, finished; }
    static class DirectSubtitles { static boolean isBusy(Exception e) { return e.getMessage().equals("busy"); } }
    final Handler main = new Handler();
    final Banner subtitleStatus = new Banner();
    int subtitleGeneration = 1;
    boolean subtitleActive(int run) { return run == subtitleGeneration; }
    String directSubtitleError(Exception e) { return e.getMessage(); }
    static void require(boolean ok) { if (!ok) throw new AssertionError(); }
''' + player[start:end] + '''
    public static void main(String[] args) {
        var fixture = new SubtitleBannerFixture();
        var display = new SubtitleProgress();
        var busy = new Exception("busy");
        fixture.failDirectSubtitles(1, display, busy);
        require(fixture.subtitleStatus.visibility == View.VISIBLE && !display.finished);
        fixture.main.advance();
        require(fixture.subtitleStatus.visibility == View.GONE);

        display.started = true;
        fixture.showTimedSubtitleStatus(1, "Noiro subtitles started");
        fixture.failDirectSubtitles(1, display, busy);
        require(fixture.subtitleStatus.visibility == View.GONE && display.started && !display.finished);

        fixture.subtitleGeneration++;
        fixture.showTimedSubtitleStatus(2, "Noiro subtitles started");
        fixture.main.tasks.remove(0).run();
        require(fixture.subtitleStatus.visibility == View.VISIBLE);
        fixture.main.advance();
        require(fixture.subtitleStatus.visibility == View.GONE);
    }
}
''')
            subprocess.run([str(java / 'javac'), '-encoding', 'UTF-8', '-d', tmp, str(harness)], check=True)
            subprocess.run([str(java / 'java'), '-cp', tmp, 'SubtitleBannerFixture'], check=True)
