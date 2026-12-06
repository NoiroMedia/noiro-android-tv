package tv.noiro.launcher;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

/** WeTrakr's public OAuth device and episode tracking APIs. */
final class WeTrakrApi {
    private static final String BASE = "https://api.wetrakr.com";

    static final class Response {
        final int status;
        final JSONObject body;
        Response(int status, JSONObject body) { this.status = status; this.body = body; }
        boolean ok() { return status >= 200 && status < 300; }
        String error() {
            JSONObject error = body.optJSONObject("error");
            return error == null ? body.optString("error") : error.optString("code");
        }
    }

    private static Response request(String method, String path, JSONObject body, String clientId, String access,
                                    String idempotencyKey) throws AccountHttp.Failure {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(BASE + path).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod(method);
            connection.setConnectTimeout(8_000);
            connection.setReadTimeout(12_000);
            connection.setRequestProperty("User-Agent", "Noiro-Android-TV/" + NoiroAccount.APP_VERSION + " (+https://noiro.tv)");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("wetrakr-api-version", "1");
            if (!clientId.isEmpty()) connection.setRequestProperty("wetrakr-api-key", clientId);
            if (!access.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + access);
            if (!idempotencyKey.isEmpty()) connection.setRequestProperty("Idempotency-Key", idempotencyKey);
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            }
            int status = connection.getResponseCode();
            try (InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                if (input == null) return new Response(status, new JSONObject());
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > 256 * 1024) throw new AccountHttp.Failure("service_unavailable");
                    output.write(buffer, 0, count);
                }
                try {
                    return new Response(status, output.size() == 0 ? new JSONObject()
                            : new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8)));
                } catch (org.json.JSONException malformed) {
                    if (status >= 400) return new Response(status, new JSONObject());
                    throw malformed;
                }
            }
        } catch (Exception unavailable) {
            throw new AccountHttp.Failure("service_unavailable");
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static Response deviceCode(String clientId) throws Exception {
        return request("POST", "/oauth/device/code", new JSONObject().put("client_id", clientId), "", "", "");
    }

    static Response deviceToken(String clientId, String code) throws Exception {
        return request("POST", "/oauth/device/token", new JSONObject().put("client_id", clientId).put("code", code), "", "", "");
    }

    static Response refresh(String refresh) throws Exception {
        return request("POST", "/oauth/token/refresh", new JSONObject().put("refresh_token", refresh), "", "", "");
    }

    static void logout(String clientId, String access, String refresh) {
        if (access.isEmpty() || refresh.isEmpty()) return;
        try { request("POST", "/oauth/logout", new JSONObject().put("refresh_token", refresh), clientId, access, ""); }
        catch (Exception unavailable) { /* The local connection has already been removed. */ }
    }

    static long accountId(String clientId, String access) throws AccountHttp.Failure {
        Response response = request("GET", "/account/settings", null, clientId, access, "");
        JSONObject account = response.body.optJSONObject("user");
        long id = response.body.optLong("id", account == null ? 0 : account.optLong("id"));
        if (!response.ok() || id <= 0) throw new AccountHttp.Failure("service_unavailable");
        return id;
    }

    static JSONObject episodePayload(String video, long watchedAt) throws Exception {
        String[] id = video.split(":", -1);
        if (id.length != 3 || !UpNextPolicy.valid("series", id[0], video)) throw new IllegalArgumentException("invalid_episode");
        JSONObject episode = new JSONObject().put("number", Integer.parseInt(id[2])).put("status", "watched")
                .put("tracked_at", java.time.Instant.ofEpochMilli(watchedAt).toString());
        JSONObject season = new JSONObject().put("number", Integer.parseInt(id[1])).put("episodes", new JSONArray().put(episode));
        JSONObject show = new JSONObject().put("ids", new JSONObject().put("imdb", id[0]))
                .put("seasons", new JSONArray().put(season));
        return new JSONObject().put("allow_rewatch", false).put("shows", new JSONArray().put(show));
    }

    static String addedPlay(JSONObject result) throws AccountHttp.Failure {
        JSONObject added = result.optJSONObject("added");
        JSONArray plays = added == null ? null : added.optJSONArray("plays");
        if (plays != null && plays.length() == 1) {
            JSONObject play = plays.optJSONObject(0);
            if (play != null && "episode".equals(play.optString("type")) && validPlay(play.optString("play_id")))
                return play.optString("play_id");
        }
        JSONObject errored = result.optJSONObject("errored");
        JSONArray episodes = errored == null ? null : errored.optJSONArray("episodes");
        if (episodes != null && episodes.length() == 1) {
            JSONObject episode = episodes.optJSONObject(0);
            String error = episode == null ? "" : episode.optString("error");
            if ("Already watched!".equals(error) || "Already added!".equals(error)) return "";
        }
        throw new AccountHttp.Failure("episode_not_synced");
    }

    static String mark(String clientId, String access, String key, String video, long watchedAt) throws Exception {
        Response response = request("POST", "/sync/tracking", episodePayload(video, watchedAt), clientId, access, key);
        if (!response.ok()) throw writeFailure(response);
        return addedPlay(response.body);
    }

    static void undo(String clientId, String access, String play) throws AccountHttp.Failure {
        if (!validPlay(play)) throw new AccountHttp.Failure("episode_not_synced");
        Response response = request("DELETE", "/sync/tracklogs/" + play, null, clientId, access, "");
        if (response.ok() && response.body.optBoolean("success") || response.status == 404 && "TRACKLOG_NOT_FOUND".equals(response.error())) return;
        throw writeFailure(response);
    }

    private static boolean validPlay(String play) { return play.matches("[a-zA-Z0-9_-]{1,96}"); }

    private static AccountHttp.Failure writeFailure(Response response) {
        if (response.status == 401 || response.status == 403) return new AccountHttp.Failure("authentication_required");
        if (response.status == 400 || response.status == 404 || response.status == 422)
            return new AccountHttp.Failure("episode_not_synced");
        return new AccountHttp.Failure(response.status == 429 ? "rate_limited" : "service_unavailable");
    }
}
