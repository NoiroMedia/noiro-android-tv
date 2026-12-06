"""Exercise the production WeTrakr outbox and API contract without Android or network access."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_noiro_launcher_local_continue import FIXTURES as LOCAL_FIXTURES


SOURCE = Path(__file__).resolve().parents[1] / "launcher-ui/app/src/tv/noiro/launcher"

FIXTURES = {
    "org/json/JSONObject.java": LOCAL_FIXTURES["org/json/JSONObject.java"].replace(
        " public String toString()", r'''
 public boolean getBoolean(String key){return optBoolean(key);}
 public boolean optBoolean(String key,boolean fallback){return values.get(key) instanceof Boolean?optBoolean(key):fallback;}
 public int optInt(String key,int fallback){return values.get(key) instanceof Number?optInt(key):fallback;}
 public long getLong(String key){return optLong(key);}
 public long optLong(String key,long fallback){return values.containsKey(key)?optLong(key):fallback;}
 public String toString()''', 1),
    "org/json/JSONArray.java": LOCAL_FIXTURES["org/json/JSONArray.java"].replace(
        " public Object opt(int index)", r'''
 public Object remove(int index){return values.remove(index);}
 public Object opt(int index)''', 1),
    "org/json/JSONException.java": "package org.json; public class JSONException extends RuntimeException {}",
    "android/content/Context.java": LOCAL_FIXTURES["android/content/Context.java"],
    "android/content/SharedPreferences.java": LOCAL_FIXTURES["android/content/SharedPreferences.java"],
    "android/os/SystemClock.java": r'''package android.os;
public class SystemClock { public static long elapsedRealtime() { return System.nanoTime() / 1_000_000; } }
''',
    "tv/noiro/launcher/SyncDependencies.java": r'''package tv.noiro.launcher;
import android.content.Context;
import org.json.JSONObject;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class NoiroAccount {
    static final String APP_VERSION = "test";
    static volatile AccountState owner = new AccountState("session", "viewer", "Viewer", "", 0);
    static AccountState current() { return owner; }
}

final class AccountHttp {
    static final class Failure extends Exception {
        final String code;
        Failure(String code) { super(code); this.code = code; }
    }
    static JSONObject call(String url, JSONObject body, String token, int timeout) {
        throw new AssertionError("Unexpected non-WeTrakr request");
    }
}

final class SessionVault {
    private static final Map<String, String> SAVED = new ConcurrentHashMap<>();
    private final String prefix;
    SessionVault(Context context, String name, String alias) { prefix = name + ":" + alias + ":"; }
    JSONObject read(String slot) { return new JSONObject(SAVED.getOrDefault(prefix + slot, "{}")); }
    void write(String slot, JSONObject state) { SAVED.put(prefix + slot, state.toString()); }
    void clear(String slot) { SAVED.remove(prefix + slot); }
}
''',
    "tv/noiro/launcher/WeTrakrHarness.java": r'''package tv.noiro.launcher;
import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

public class WeTrakrHarness {
    private static final String PLAY = "0123456789abcdef01234567";
    private static final String EPISODE = "tt1234567:4:11";
    private static final String PRIOR_EPISODE = "tt1234567:4:10";
    private static final List<Call> CALLS = new CopyOnWriteArrayList<>();
    private static final Queue<Boolean> TRACKING = new ConcurrentLinkedQueue<>();

    private record Call(String method, String path, String key, String client, String bearer, JSONObject body) {}

    private static final class FixtureConnection extends HttpURLConnection {
        private final ByteArrayOutputStream request = new ByteArrayOutputStream();
        private JSONObject response;

        FixtureConnection(URL url) { super(url); }
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() {}
        @Override public OutputStream getOutputStream() { return request; }
        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream(response.toString().getBytes(StandardCharsets.UTF_8));
        }

        @Override public int getResponseCode() throws IOException {
            String path = url.getPath();
            JSONObject body = request.size() == 0 ? null : new JSONObject(request.toString(StandardCharsets.UTF_8));
            CALLS.add(new Call(getRequestMethod(), path, getRequestProperty("Idempotency-Key"),
                    getRequestProperty("wetrakr-api-key"), getRequestProperty("Authorization"), body));
            if ("/sync/tracking".equals(path)) {
                Boolean acknowledge = TRACKING.poll();
                if (acknowledge == null) throw new AssertionError("Unexpected tracking write");
                if (!acknowledge) throw new IOException("simulated offline transport");
                int episode = body.optJSONArray("shows").getJSONObject(0).optJSONArray("seasons").getJSONObject(0)
                        .optJSONArray("episodes").getJSONObject(0).optInt("number");
                if (episode == 10) {
                    response = new JSONObject().put("errored", new JSONObject().put("episodes",
                            new JSONArray().put(new JSONObject().put("error", "Already watched!"))));
                } else {
                    response = new JSONObject().put("added", new JSONObject().put("plays", new JSONArray()
                            .put(new JSONObject().put("type", "episode").put("play_id", PLAY))));
                }
            } else if (path.equals("/sync/tracklogs/" + PLAY) || path.equals("/oauth/logout")) {
                response = new JSONObject().put("success", true);
            } else {
                throw new AssertionError("Unexpected path " + path);
            }
            return 200;
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (!condition.getAsBoolean()) {
            check(System.nanoTime() < deadline, "Timed out waiting for the sync worker");
            Thread.sleep(10);
        }
    }

    private static void seed(Context context, AccountState owner) throws Exception {
        JSONObject state = new JSONObject().put("subject", 42).put("binding", "test-binding")
                .put("client", "test-client").put("access", "test-access").put("refresh", "test-refresh")
                .put("expires", System.currentTimeMillis() + 120_000L);
        new SessionVault(context, "wetrakr_encrypted", "NoiroWeTrakrV1")
                .write(PlayerSegmentStore.key(owner, "WeTrakr") + ".", state);
    }

    private static void exactPayload(Call call) {
        check(call.method.equals("POST") && call.path.equals("/sync/tracking"), "Wrong tracking endpoint");
        check("test-client".equals(call.client) && "Bearer test-access".equals(call.bearer), "Missing account binding headers");
        check(!call.body.optBoolean("allow_rewatch", true), "An old WeTrakr play must be kept intact");
        JSONArray shows = call.body.optJSONArray("shows");
        check(shows.length() == 1, "Write must target one show");
        JSONObject show = shows.getJSONObject(0);
        check(show.optJSONObject("ids").getString("imdb").equals("tt1234567"), "Wrong IMDb identity");
        JSONArray seasons = show.optJSONArray("seasons");
        check(seasons.length() == 1 && seasons.getJSONObject(0).optInt("number") == 4, "Wrong season");
        JSONArray episodes = seasons.getJSONObject(0).optJSONArray("episodes");
        check(episodes.length() == 1, "Write must target one episode");
        JSONObject episode = episodes.getJSONObject(0);
        check(episode.optInt("number") == 11 && "watched".equals(episode.getString("status")), "Wrong episode watch state");
        check(Instant.parse(episode.getString("tracked_at")).toEpochMilli() > 0, "Missing watch timestamp");
    }

    private static void run() throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> protocol.equals("https") ? new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) {
                check(url.getHost().equals("api.wetrakr.com"), "Unexpected host");
                return new FixtureConnection(url);
            }
        } : null);
        AccountState owner = NoiroAccount.current();
        Context device = new Context();
        check(WeTrakrSync.enqueueEpisode(device, owner, EPISODE, true) == WeTrakrSync.EnqueueResult.NOT_CONNECTED,
                "Disconnected marking must stay local");
        check(WeTrakrSync.pendingCount(device, owner) == 0 && CALLS.isEmpty(), "No connected account may inherit the mark");
        seed(device, owner);
        check(WeTrakrSync.enqueueEpisode(device, owner, "tt1234567", true) == WeTrakrSync.EnqueueResult.QUEUE_FAILED,
                "A show ID cannot enter the episode outbox");
        check(WeTrakrSync.enqueueEpisode(device, owner, PRIOR_EPISODE, false) == WeTrakrSync.EnqueueResult.QUEUED,
                "Undo can safely resolve without a Noiro play");
        await(() -> WeTrakrSync.pendingCount(device, owner) == 0);
        check(CALLS.isEmpty(), "Undo of unowned history must not call DELETE");

        TRACKING.add(false);
        check(WeTrakrSync.enqueueEpisode(device, owner, EPISODE, true) == WeTrakrSync.EnqueueResult.QUEUED, "Expected queued mark");
        await(() -> CALLS.size() == 1);
        check(WeTrakrSync.pendingCount(device, owner) == 1, "Failed transport discarded the durable write");
        NoiroAccount.owner = new AccountState("other-session", "other-viewer", "Other", "", 0);
        check(WeTrakrSync.enqueueEpisode(device, owner, EPISODE, false) == WeTrakrSync.EnqueueResult.QUEUE_FAILED,
                "A stale Noiro account must not enqueue a mutation");
        check(WeTrakrSync.pendingCount(device, NoiroAccount.owner) == 0, "Another Noiro account can see the queued episode");

        NoiroAccount.owner = owner;
        Context reopened = new Context();
        TRACKING.add(true);
        WeTrakrSync.resume(reopened);
        await(() -> WeTrakrSync.pendingCount(reopened, owner) == 0);
        check(CALLS.size() == 2, "Expected exactly one transport retry");
        Call first = CALLS.get(0), retry = CALLS.get(1);
        exactPayload(first);
        exactPayload(retry);
        check(first.key != null && !first.key.isEmpty() && first.key.equals(retry.key), "Retry must retain its idempotency key");

        check(WeTrakrSync.enqueueEpisode(reopened, owner, EPISODE, false) == WeTrakrSync.EnqueueResult.QUEUED, "Undo was not queued");
        await(() -> WeTrakrSync.pendingCount(reopened, owner) == 0);
        check(CALLS.size() == 3 && CALLS.get(2).method.equals("DELETE") && CALLS.get(2).path.equals("/sync/tracklogs/" + PLAY),
                "Undo must remove only the play acknowledged for this episode");

        TRACKING.add(true);
        WeTrakrSync.enqueueEpisode(reopened, owner, PRIOR_EPISODE, true);
        await(() -> WeTrakrSync.pendingCount(reopened, owner) == 0);
        WeTrakrSync.enqueueEpisode(reopened, owner, PRIOR_EPISODE, false);
        await(() -> WeTrakrSync.pendingCount(reopened, owner) == 0);
        check(CALLS.size() == 4 && CALLS.get(3).path.equals("/sync/tracking"),
                "Undo after an already-watched ACK must leave existing WeTrakr history alone");
        check(WeTrakrSync.disconnect(reopened, owner), "Could not disconnect the fixture account");
        await(() -> CALLS.size() == 5);
        check(CALLS.get(4).path.equals("/oauth/logout"), "Disconnect must not delete episode history");
    }

    public static void main(String[] args) {
        try {
            run();
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
        System.exit(0);
    }
}
''',
}


class WeTrakrSyncTests(unittest.TestCase):
    def test_durable_dispatch_targets_only_the_marked_episode_and_own_play(self):
        java = Path(os.environ["JAVA_HOME"]) / "bin"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            files = [SOURCE / name for name in ("AccountState.java", "UpNextPolicy.java", "PlayerSessionPolicy.java",
                                               "PlayerSegmentStore.java", "WeTrakrApi.java", "WeTrakrSync.java")]
            for name, text in FIXTURES.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text)
                files.append(path)
            subprocess.run([str(java / "javac"), "-d", tmp, *map(str, files)], check=True)
            subprocess.run([str(java / "java"), "-cp", tmp, "tv.noiro.launcher.WeTrakrHarness"], check=True, timeout=15)
