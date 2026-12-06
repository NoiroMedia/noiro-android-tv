package tv.noiro.launcher;

import android.content.Context;
import android.os.SystemClock;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Durable per-account outbox for explicit episode marks. Each undo targets an acknowledged Noiro play. */
final class WeTrakrSync {
    enum EnqueueResult { QUEUED, NOT_CONNECTED, QUEUE_FAILED }

    private static final int MAX_PENDING = 128;
    private static final ScheduledThreadPoolExecutor WORKER = new ScheduledThreadPoolExecutor(1,
            task -> new Thread(task, "noiro-wetrakr"));
    private static ScheduledFuture<?> scheduled;
    private static int scheduleGeneration;
    private static long retryDelay = 30;

    static final class Pairing {
        final String clientId, userCode, verificationUrl;
        final int expiresIn, interval;
        private final String deviceCode;
        private final long deadline;

        Pairing(String clientId, JSONObject response) throws AccountHttp.Failure {
            this.clientId = clientId;
            deviceCode = response.optString("device_code");
            userCode = response.optString("user_code");
            if (!deviceCode.matches("[a-zA-Z0-9_-]{16,256}") || !userCode.matches("[A-Z0-9]{6}"))
                throw new AccountHttp.Failure("service_unavailable");
            verificationUrl = "https://wetrakr.com/activate?code=" + userCode;
            expiresIn = Math.max(1, Math.min(900, response.optInt("expires_in", 600)));
            interval = Math.max(5, Math.min(60, response.optInt("interval", 5)));
            deadline = SystemClock.elapsedRealtime() + expiresIn * 1_000L;
        }
    }

    static Pairing beginPairing(String clientId) throws Exception {
        String id = clientId.trim();
        if (!id.matches("[a-zA-Z0-9_-]{6,160}")) throw new AccountHttp.Failure("invalid_client");
        WeTrakrApi.Response response = WeTrakrApi.deviceCode(id);
        if (response.ok()) return new Pairing(id, response.body);
        if (response.status == 401 || response.status == 423) throw new AccountHttp.Failure("invalid_client");
        throw new AccountHttp.Failure(response.status == 429 ? "rate_limited" : "service_unavailable");
    }

    static boolean finishPairing(Context context, AccountState owner, Pairing pairing) throws Exception {
        int interval = pairing.interval;
        while (current(owner) && SystemClock.elapsedRealtime() < pairing.deadline) {
            Thread.sleep(interval * 1_000L);
            if (!current(owner) || SystemClock.elapsedRealtime() >= pairing.deadline) break;
            WeTrakrApi.Response token = WeTrakrApi.deviceToken(pairing.clientId, pairing.deviceCode);
            if (token.ok()) {
                String access = token.body.optString("access_token");
                if (access.isEmpty()) throw new AccountHttp.Failure("service_unavailable");
                long subject = WeTrakrApi.accountId(pairing.clientId, access);
                synchronized (WeTrakrSync.class) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    if (!current(owner)) return false;
                    JSONObject state;
                    try { state = state(context, owner); }
                    catch (Exception unreadable) { state = new JSONObject(); }
                    if (state.optLong("subject") != subject || !pairing.clientId.equals(state.optString("client")))
                        state = new JSONObject();
                    state.put("client", pairing.clientId).put("subject", subject).put("binding", UUID.randomUUID().toString());
                    setTokens(state, token.body);
                    save(context, owner, state);
                    schedule(context, 0);
                }
                return true;
            }
            if (token.status == 400 && "authorization_pending".equals(token.error())) continue;
            if (token.status == 429 && "slow_down".equals(token.error())) {
                interval = Math.min(60, interval + 5);
                continue;
            }
            if (token.status == 418) throw new AccountHttp.Failure("authorization_declined");
            if (token.status == 410 || token.status == 409 || token.status == 404) break;
            if (token.status == 401) throw new AccountHttp.Failure("invalid_client");
            throw new AccountHttp.Failure("service_unavailable");
        }
        if (!current(owner)) return false;
        throw new AccountHttp.Failure("expired_token");
    }

    static synchronized String clientId(Context context, AccountState owner) {
        try { return current(owner) ? state(context, owner).optString("client") : ""; }
        catch (Exception unavailable) { return ""; }
    }

    static synchronized boolean connected(Context context, AccountState owner) {
        try { return current(owner) && connected(state(context, owner)); }
        catch (Exception unavailable) { return false; }
    }

    static synchronized int pendingCount(Context context, AccountState owner) {
        try { return current(owner) ? queue(state(context, owner)).length() : 0; }
        catch (Exception unavailable) { return 0; }
    }

    static synchronized boolean disconnect(Context context, AccountState owner) {
        if (!current(owner)) return false;
        try {
            JSONObject state;
            try { state = state(context, owner); }
            catch (Exception unreadable) { state = new JSONObject(); }
            vault(context).clear(slot(owner));
            String client = state.optString("client"), access = state.optString("access"), refresh = state.optString("refresh");
            WORKER.execute(() -> WeTrakrApi.logout(client, access, refresh));
            return true;
        } catch (Exception unavailable) { return false; }
    }

    static synchronized EnqueueResult enqueueEpisode(Context context, AccountState owner, String video, boolean watched) {
        int separator = video == null ? -1 : video.indexOf(':');
        if (separator < 0 || !UpNextPolicy.valid("series", video.substring(0, separator), video) || !current(owner))
            return EnqueueResult.QUEUE_FAILED;
        try {
            JSONObject state = state(context, owner);
            boolean connected = connected(state);
            if (!connected && state.optLong("subject") <= 0) return EnqueueResult.NOT_CONNECTED;
            JSONArray entries = queue(state);
            JSONObject latest = null;
            for (int i = entries.length() - 1; i >= 0; i--) {
                JSONObject entry = entries.getJSONObject(i);
                if (!video.equals(entry.optString("video"))) continue;
                if (entry.optBoolean("failed")) entries.remove(i);
                else if (latest == null) latest = entry;
            }
            if (latest == null || latest.optBoolean("watched") != watched) {
                if (entries.length() >= MAX_PENDING) return EnqueueResult.QUEUE_FAILED;
                entries.put(new JSONObject().put("video", video).put("watched", watched).put("time", System.currentTimeMillis())
                        .put("key", UUID.randomUUID().toString()));
            }
            save(context, owner, state.put("queue", entries));
            if (connected) schedule(context, 0);
            return connected ? EnqueueResult.QUEUED : EnqueueResult.NOT_CONNECTED;
        } catch (Exception unavailable) { return EnqueueResult.QUEUE_FAILED; }
    }

    static synchronized void retry(Context context, AccountState owner) {
        if (!current(owner)) return;
        try {
            JSONObject state = state(context, owner);
            if (!connected(state)) return;
            JSONArray entries = queue(state);
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                if (!entry.optBoolean("failed")) continue;
                entry.remove("failed");
                entry.put("key", UUID.randomUUID().toString());
            }
            save(context, owner, state);
            schedule(context, 0);
        } catch (Exception unavailable) { /* Leave the durable queue for the next retry. */ }
    }

    static void resume(Context context) { schedule(context, 0); }

    private static synchronized void schedule(Context context, long seconds) {
        if (scheduled != null && !scheduled.isDone()) {
            if (scheduled.getDelay(TimeUnit.SECONDS) <= seconds) return;
            scheduled.cancel(false);
        }
        Context app = context.getApplicationContext();
        int generation = ++scheduleGeneration;
        scheduled = WORKER.schedule(() -> {
            synchronized (WeTrakrSync.class) {
                if (generation != scheduleGeneration) return;
                scheduled = null;
            }
            drain(app, NoiroAccount.current());
        }, seconds, TimeUnit.SECONDS);
    }

    private static void drain(Context context, AccountState owner) {
        try {
            while (current(owner)) {
                JSONObject state;
                synchronized (WeTrakrSync.class) { state = state(context, owner); }
                if (!connected(state)) return;
                JSONObject job = next(queue(state));
                if (job == null) { retryDelay = 30; return; }
                String binding = state.getString("binding"), video = job.getString("video");
                boolean failed = false;
                String play = plays(state).optString(video);
                try {
                    if (state.optLong("expires") <= System.currentTimeMillis() + 60_000) state = refresh(context, owner, state);
                    try { play = write(context, owner, state, job, play); }
                    catch (AccountHttp.Failure error) {
                        if (!"authentication_required".equals(error.code)) throw error;
                        state = refresh(context, owner, state);
                        play = write(context, owner, state, job, play);
                    }
                } catch (AccountHttp.Failure error) {
                    if ("binding_changed".equals(error.code)) return;
                    if ("authentication_required".equals(error.code)) { invalidate(context, owner, binding); return; }
                    if (!"episode_not_synced".equals(error.code)) throw error;
                    failed = true;
                }
                acknowledge(context, owner, binding, job, play, failed);
                retryDelay = 30;
            }
        } catch (Exception unavailable) {
            if (!current(owner)) return;
            schedule(context, retryDelay);
            retryDelay = Math.min(300, retryDelay * 2);
        }
    }

    private static String write(Context context, AccountState owner, JSONObject state, JSONObject job, String play) throws Exception {
        synchronized (WeTrakrSync.class) { boundState(context, owner, state.getString("binding")); }
        String client = state.getString("client"), access = state.getString("access");
        if (job.getBoolean("watched")) {
            return play.isEmpty() ? WeTrakrApi.mark(client, access, job.getString("key"), job.getString("video"), job.getLong("time")) : play;
        }
        if (!play.isEmpty()) WeTrakrApi.undo(client, access, play);
        return "";
    }

    private static JSONObject refresh(Context context, AccountState owner, JSONObject state) throws Exception {
        String binding = state.getString("binding");
        synchronized (WeTrakrSync.class) { boundState(context, owner, binding); }
        WeTrakrApi.Response response = WeTrakrApi.refresh(state.getString("refresh"));
        if (response.status == 401) throw new AccountHttp.Failure("authentication_required");
        if (!response.ok()) throw new AccountHttp.Failure("service_unavailable");
        synchronized (WeTrakrSync.class) {
            JSONObject latest = boundState(context, owner, binding);
            setTokens(latest, response.body);
            save(context, owner, latest);
            return latest;
        }
    }

    private static synchronized void acknowledge(Context context, AccountState owner, String binding, JSONObject job,
                                                 String play, boolean failed) throws Exception {
        JSONObject state = boundState(context, owner, binding);
        JSONArray entries = queue(state);
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            if (!job.getString("key").equals(entry.optString("key"))) continue;
            if (failed) entry.put("failed", true);
            else {
                entries.remove(i);
                JSONObject plays = plays(state);
                String video = job.getString("video");
                for (int older = i - 1; older >= 0; older--) {
                    JSONObject previous = entries.getJSONObject(older);
                    if (previous.optBoolean("failed") && video.equals(previous.optString("video"))) entries.remove(older);
                }
                if (play.isEmpty()) plays.remove(video);
                else plays.put(video, play);
                state.put("plays", plays);
            }
            break;
        }
        save(context, owner, state);
    }

    private static synchronized void invalidate(Context context, AccountState owner, String binding) throws Exception {
        JSONObject state = boundState(context, owner, binding);
        state.remove("access");
        state.remove("refresh");
        save(context, owner, state);
    }

    private static JSONObject boundState(Context context, AccountState owner, String binding) throws Exception {
        if (!current(owner)) throw new AccountHttp.Failure("binding_changed");
        JSONObject state = state(context, owner);
        if (!binding.equals(state.optString("binding")) || !connected(state)) throw new AccountHttp.Failure("binding_changed");
        return state;
    }

    private static void setTokens(JSONObject state, JSONObject token) throws Exception {
        String access = token.optString("access_token"), refresh = token.optString("refresh_token", token.optString("new_refresh_token"));
        long lifetime = token.optLong("expires_in", 604_800);
        if (access.isEmpty() || refresh.isEmpty() || lifetime < 1 || lifetime > 604_800)
            throw new AccountHttp.Failure("service_unavailable");
        state.put("access", access).put("refresh", refresh).put("expires", System.currentTimeMillis() + lifetime * 1_000L);
    }

    private static boolean current(AccountState owner) { return NoiroAccount.current().owns(owner.authKey, owner.uid); }
    private static boolean connected(JSONObject state) { return !state.optString("access").isEmpty() && !state.optString("refresh").isEmpty(); }
    private static SessionVault vault(Context context) { return new SessionVault(context, "wetrakr_encrypted", "NoiroWeTrakrV1"); }
    private static String slot(AccountState owner) { return PlayerSegmentStore.key(owner, "WeTrakr") + "."; }
    private static JSONObject state(Context context, AccountState owner) throws Exception { return vault(context).read(slot(owner)); }
    private static void save(Context context, AccountState owner, JSONObject state) throws Exception { vault(context).write(slot(owner), state); }
    private static JSONArray queue(JSONObject state) { JSONArray value = state.optJSONArray("queue"); return value == null ? new JSONArray() : value; }
    private static JSONObject plays(JSONObject state) { JSONObject value = state.optJSONObject("plays"); return value == null ? new JSONObject() : value; }
    private static JSONObject next(JSONArray queue) {
        for (int i = 0; i < queue.length(); i++) {
            JSONObject entry = queue.optJSONObject(i);
            if (entry != null && !entry.optBoolean("failed")) return entry;
        }
        return null;
    }
}
