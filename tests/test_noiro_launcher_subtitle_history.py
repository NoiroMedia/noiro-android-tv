"""Exercise local subtitle choices with real history, release and hashing code."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "launcher-ui/app/src/tv/noiro/launcher"


class SubtitleHistoryTests(unittest.TestCase):
    def test_matching_scope_recency_and_private_storage(self):
        files = {
            "android/content/SharedPreferences.java": r'''package android.content;
public interface SharedPreferences {
    String getString(String key, String fallback);
    Editor edit();
    interface Editor {
        Editor putString(String key, String value);
        boolean commit();
        void apply();
    }
}
''',
            "android/content/Context.java": r'''package android.content;
import java.util.HashMap;
import java.util.Map;

public class Context {
    public static final int MODE_PRIVATE = 0;
    public final Map<String, String> values = new HashMap<>();

    public SharedPreferences getSharedPreferences(String name, int mode) {
        if (mode != MODE_PRIVATE || !name.equals("subtitle-history")) throw new AssertionError(name);
        return new SharedPreferences() {
            public String getString(String key, String fallback) { return values.getOrDefault(key, fallback); }
            public Editor edit() {
                return new Editor() {
                    private final Map<String, String> changes = new HashMap<>();
                    public Editor putString(String key, String value) { changes.put(key, value); return this; }
                    public boolean commit() { values.putAll(changes); return true; }
                    public void apply() { commit(); }
                };
            }
        };
    }
}
''',
            "org/json/JSONException.java": r'''package org.json;
public class JSONException extends Exception {}
''',
            "org/json/JSONObject.java": r'''package org.json;
import java.util.LinkedHashMap;
import java.util.Map;

public class JSONObject {
    private final Map<String, Object> values = new LinkedHashMap<>();
    public JSONObject() {}
    public JSONObject(String input) { throw new AssertionError("Unexpected object parsing"); }
    JSONObject(JSONObject other) { values.putAll(other.values); }
    public JSONObject put(String key, Object value) throws JSONException { values.put(key, value); return this; }
    public String getString(String key) { return (String) values.get(key); }
    public long getLong(String key) { return ((Number) values.get(key)).longValue(); }
    public String optString(String key) { return (String) values.getOrDefault(key, ""); }
    public long optLong(String key) { return optLong(key, 0); }
    public long optLong(String key, long fallback) { return ((Number) values.getOrDefault(key, fallback)).longValue(); }
    public JSONArray optJSONArray(String key) { return (JSONArray) values.get(key); }
    public JSONObject optJSONObject(String key) { return (JSONObject) values.get(key); }
    @Override public String toString() { return values.toString(); }
}
''',
            "org/json/JSONArray.java": r'''package org.json;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Detached in-process serialization double, with keys and fields visible in the stored text. */
public class JSONArray {
    private static final Map<String, List<JSONObject>> snapshots = new HashMap<>();
    private final List<JSONObject> values = new ArrayList<>();
    public JSONArray() {}
    public JSONArray(String input) throws JSONException {
        if (input.equals("[]")) return;
        List<JSONObject> snapshot = snapshots.get(input);
        if (snapshot == null) throw new JSONException();
        snapshot.forEach(item -> values.add(new JSONObject(item)));
    }
    public JSONArray put(JSONObject item) { values.add(item); return this; }
    public int length() { return values.size(); }
    public JSONObject getJSONObject(int index) { return values.get(index); }
    public JSONObject optJSONObject(int index) { return index < values.size() ? values.get(index) : null; }
    @Override public String toString() {
        String text = values.toString();
        List<JSONObject> snapshot = new ArrayList<>();
        values.forEach(item -> snapshot.add(new JSONObject(item)));
        snapshots.put(text, snapshot);
        return text;
    }
}
''',
            "HistoryHarness.java": r'''package tv.noiro.launcher;
import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

class NoiroAccount {
    static AccountState signedIn;
    static AccountState current() { return signedIn; }
}
class AccountHttp {
    static JSONObject call(String url, JSONObject body, String token, int timeout) {
        throw new AssertionError("Unexpected network request");
    }
}
class StremioStreams {
    static final class Source {
        final String addon = "private-stream-addon", videoSize = "2892348953";
        final String url, videoHash;
        Source(String url, String videoHash) { this.url = url; this.videoHash = videoHash; }
    }
}
class AddonSubtitles {
    static final class Option {
        final String provider, id, language, url;
        Option(String provider, String id, String language, String url) {
            this.provider = provider; this.id = id; this.language = language; this.url = url;
        }
    }
}
public class HistoryHarness {
    private static final String FIRST = "tt1234567:2:3", NEXT = "tt1234567:2:4";
    private static final String STREAM_URL = "https://example.invalid/watch?token=private-stream-token";
    private static final String SUBTITLE_URL = "https://example.invalid/subtitle?token=private-subtitle-token";

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static SubtitleRelease release(int episode, String rate, String group) {
        return new SubtitleRelease("PRIVATE-TITLE.S02E0" + episode + ".BluRay-1080p-x265-" + rate + "fps-" + group + ".mkv", "", 0);
    }

    public static void main(String[] args) throws Exception {
        Context context = new Context();
        AccountState owner = new AccountState("private-session-one", "private-account-one", "Viewer", "private-metadata-key", 0);
        AccountState other = new AccountState("private-session-two", "private-account-two", "Viewer", "", 0);
        NoiroAccount.signedIn = owner;
        var video = new StremioStreams.Source(STREAM_URL, "0123456789abcdef");
        var nextVideo = new StremioStreams.Source(STREAM_URL, "0023456789abcdef");
        var otherCut = new StremioStreams.Source(STREAM_URL, "0093456789abcdef");
        var firstRelease = release(3, "25", "njinja");
        var nextRelease = release(4, "25", "njinja");
        var firstOption = new AddonSubtitles.Option("private-provider-one", "private-id-one", "hr", SUBTITLE_URL);
        var nextOption = new AddonSubtitles.Option(firstOption.provider, "private-id-next", "hr", SUBTITLE_URL);
        var betterOption = new AddonSubtitles.Option("private-provider-two", "private-id-two", "en", SUBTITLE_URL);

        SubtitleHistory.save(context, owner, FIRST, video, firstRelease, firstOption, "bos");
        var renewedUrl = new StremioStreams.Source(STREAM_URL + "2", video.videoHash.toUpperCase());
        var replay = SubtitleHistory.load(context, owner, FIRST, renewedUrl, firstRelease);
        check(replay.exact(owner, firstOption) && replay.language.equals("bs"), "matching video remembers the exact choice independently of its URL");
        var next = SubtitleHistory.load(context, owner, NEXT, nextVideo, nextRelease);
        check(next.exact.isEmpty() && next.preferredProvider(owner, nextOption) && next.language.equals("bs"),
                "same series and release family remember the provider and display language, not the old episode's subtitle ID");
        check(SubtitleHistory.load(context, owner, FIRST, otherCut, release(3, "23.976", "njinja")).provider.isEmpty(), "different frame rate stays isolated");
        check(SubtitleHistory.load(context, owner, NEXT, otherCut, release(4, "25", "othergroup")).provider.isEmpty(), "different release group stays isolated");
        check(SubtitleHistory.load(context, other, FIRST, video, firstRelease).provider.isEmpty(), "another account cannot read this choice");

        var noHashContext = new Context();
        var noHash = new StremioStreams.Source(STREAM_URL, "");
        var renewedNoHash = new StremioStreams.Source(STREAM_URL + "2", "");
        SubtitleHistory.save(noHashContext, owner, FIRST, noHash, firstRelease, firstOption, "bos");
        check(SubtitleHistory.load(noHashContext, owner, FIRST, renewedNoHash, firstRelease).exact(owner, firstOption),
                "a known filename and size can remember the exact option when the stream provides no hash");

        NoiroAccount.signedIn = other;
        SubtitleHistory.save(context, owner, FIRST, video, firstRelease, betterOption, "hr");
        check(SubtitleHistory.load(context, owner, FIRST, video, firstRelease).exact(owner, firstOption), "stale background completion cannot overwrite history");
        NoiroAccount.signedIn = owner;
        SubtitleHistory.save(context, owner, FIRST, video, firstRelease, betterOption, "hrv");
        var newest = SubtitleHistory.load(context, owner, FIRST, video, firstRelease);
        check(newest.exact(owner, betterOption) && !newest.exact(owner, firstOption) && newest.language.equals("hr"), "newer completed choice replaces the old one");
        var newestFamily = SubtitleHistory.load(context, owner, NEXT, nextVideo, nextRelease);
        check(newestFamily.preferredProvider(owner, betterOption) && newestFamily.language.equals("hr"), "next episode inherits the newer choice");

        check(context.values.size() == 1, "single private preference for this account");
        var entry = context.values.entrySet().iterator().next();
        check(entry.getKey().matches("[0-9a-f]{64}"), "preference key is hashed");
        var entries = new JSONArray(entry.getValue());
        check(entries.length() == 1, "exact choice was replaced instead of duplicated");
        for (String field : new String[]{"video", "series", "option", "provider"})
            check(entries.getJSONObject(0).optString(field).matches("[0-9a-f]{64}"), "stored identity is hashed: " + field);
        for (String secret : new String[]{STREAM_URL, SUBTITLE_URL, owner.uid, owner.authKey, owner.tmdbKey,
                video.addon, video.videoHash, "private-title", betterOption.provider, betterOption.id, FIRST})
            check(!entry.getValue().contains(secret), "raw source or account data was stored");
    }
}
''',
        }
        java = Path(os.environ["JAVA_HOME"]) / "bin"
        with tempfile.TemporaryDirectory() as temporary:
            paths = []
            for relative, source in files.items():
                path = Path(temporary) / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(source, encoding="utf-8")
                paths.append(path)
            paths.extend(SOURCE / name for name in (
                "AccountState.java", "PlayerSegmentStore.java", "PlayerSessionPolicy.java",
                "SubtitleHistory.java", "SubtitleRelease.java", "SubtitleSelection.java",
            ))
            subprocess.run([java / "javac", "-encoding", "UTF-8", "-d", temporary, *paths], check=True)
            subprocess.run([java / "java", "-cp", temporary, "tv.noiro.launcher.HistoryHarness"], check=True)
