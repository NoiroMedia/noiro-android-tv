package tv.noiro.launcher;

import android.content.Context;
import org.json.JSONObject;

/** Native Noiro account v1. It does not grant or change any Stremio/cloud playback lease. */
final class NoiroIdentity {
    private static NoiroIdentitySession sessions;

    static synchronized void init(Context context) {
        if (sessions == null) sessions = new NoiroIdentitySession(new NoiroIdentityVault(context.getApplicationContext()));
    }

    static NoiroIdentityState current() { return sessions.current(); }
    static NoiroIdentitySession.Ticket snapshot() { return sessions.snapshot(); }
    static NoiroIdentitySession.Ticket beginLogin() { return sessions.beginLogin(); }
    static void cancel(NoiroIdentitySession.Ticket ticket) { sessions.cancel(ticket); }
    static boolean isCurrent(NoiroIdentitySession.Ticket ticket) { return sessions.current(ticket); }
    static long now() { return System.currentTimeMillis() / 1000L; }

    static boolean available() throws NoiroIdentityHttp.Failure {
        JSONObject value = NoiroIdentityHttp.call("capabilities", null, "");
        JSONObject features = value.optJSONObject("features");
        return value.optInt("version") == 1 && value.optBoolean("enabled")
                && features != null && features.optBoolean("passwordLogin");
    }

    static NoiroIdentityState login(String email, char[] password) throws Exception {
        JSONObject request = new JSONObject();
        try {
            request.put("email", email.trim()).put("password", new String(password)).put("deviceName", "Android TV");
            JSONObject response = NoiroIdentityHttp.call("login", request, "");
            return parse(response, response.optString("accessToken"));
        } finally {
            request.remove("password");
            java.util.Arrays.fill(password, '\0');
        }
    }

    static boolean accept(NoiroIdentitySession.Ticket ticket, NoiroIdentityState state) throws Exception {
        return sessions.install(ticket, state, now());
    }

    static void refresh(NoiroIdentitySession.Ticket ticket) throws Exception {
        if (!sessions.current(ticket) || !ticket.owner.present()) return;
        if (!ticket.owner.valid(now())) {
            sessions.clear(ticket);
            throw new NoiroIdentityHttp.Failure("authentication_required");
        }
        try {
            JSONObject response = NoiroIdentityHttp.call("me", null, ticket.owner.token);
            NoiroIdentityState next = parse(response, ticket.owner.token);
            sessions.refresh(ticket, next, now());
        } catch (NoiroIdentityHttp.Failure failure) {
            if (failure.code.equals("authentication_required")) sessions.clear(ticket);
            throw failure;
        }
    }

    static boolean clear(NoiroIdentitySession.Ticket ticket) throws Exception { return sessions.clear(ticket); }

    /** Called after local sign-out; failure must never restore the local session. */
    static void revoke(NoiroIdentityState state) throws Exception {
        if (!state.present()) return;
        JSONObject response = NoiroIdentityHttp.call("logout", new JSONObject(), state.token);
        if (!response.optBoolean("ok")) throw new NoiroIdentityHttp.Failure("service_unavailable");
    }

    private static NoiroIdentityState parse(JSONObject response, String token) throws Exception {
        JSONObject user = response.optJSONObject("user");
        Object expiry = response.opt("expiresAt");
        if (user == null || !(expiry instanceof Number)) throw new NoiroIdentityHttp.Failure("service_unavailable");
        long seconds = ((Number) expiry).longValue();
        if (((Number) expiry).doubleValue() != seconds) throw new NoiroIdentityHttp.Failure("service_unavailable");
        NoiroIdentityState state = new NoiroIdentityState(token, user.optString("id"), user.optString("email"),
                user.optString("username"), user.optString("displayName"), seconds);
        if (!state.valid(now())) throw new NoiroIdentityHttp.Failure("service_unavailable");
        return state;
    }
}
