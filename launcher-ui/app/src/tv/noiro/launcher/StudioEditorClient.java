package tv.noiro.launcher;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONObject;
import org.json.JSONTokener;

/** JSON transport for the editor bundled in this APK. The device credential stays in native code. */
final class StudioEditorClient {
    private static final String ACCOUNT = "/api/account/";
    private static final String API = "https://noiro.tv/api/stremio-for-kodi/v1/studio-editor/";
    private static final int MAX_JSON_BYTES = 2 * 1024 * 1024;
    private static final Set<String> ROUTES = new HashSet<>(Arrays.asList(
            "bootstrap", "studio-profiles", "studio-home", "studio-stremio", "studio-stremio/import", "studio-stremio/install",
            "studio-stremio/template", "studio-import", "studio-lists", "studio-continue", "studio-collection-folder",
            "studio-catalog", "studio-collection-addons", "studio-capabilities", "viewer-profiles", "viewer-profiles/restore",
            "catalog-layout", "provider-keys", "noiro-artwork", "mdblist", "stremio", "stremio/library", "stremio/continue-watching",
            "stremio/kodi-settings", "stremio/settings", "stremio/refresh", "stremio/addons/preview", "stremio/addons/install",
            "stremio/catalogs", "stremio/catalogs/publish", "stremio/catalogs/revoke", "trakt", "trakt/continue-watching",
            "trakt/lists", "trakt/watchlist", "trakt/sync-settings", "simkl", "simkl/library", "wetrakr", "wetrakr/continue-watching",
            "wetrakr/lists", "wetrakr/watchlist", "wetrakr/scrobble-settings", "trakt/connect", "simkl/connect", "wetrakr/connect"));
    private static final Pattern ROUTE_WITH_ID = Pattern.compile("(?:trakt|wetrakr)/lists/[0-9]{1,15}/items"
            + "|provider-keys/(?:fanart|tmdb|mdblist|Gemini|Groq|DeepSeek)|provider-keys/(?:Gemini|Groq|DeepSeek)/models");
    private static final Set<String> METHODS = new HashSet<>(Arrays.asList("GET", "POST", "PUT", "PATCH", "DELETE"));

    private StudioEditorClient() {}

    static final class Result {
        final int status;
        final Object body;
        Result(int status, Object body) { this.status = status; this.body = body; }
    }

    static String route(String path, String method) {
        if (!METHODS.contains(method) || path == null || !path.startsWith(ACCOUNT) || path.length() > 2_048) return null;
        try {
            URI uri = new URI(path);
            if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getRawFragment() != null) return null;
            String rawPath = uri.getRawPath();
            String name = rawPath.substring(ACCOUNT.length());
            if (!ROUTES.contains(name) && !ROUTE_WITH_ID.matcher(name).matches()) return null;
            if ("bootstrap".equals(name) && (!"GET".equals(method) || uri.getRawQuery() != null)) return null;
            return name + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        } catch (IllegalArgumentException | java.net.URISyntaxException invalid) { return null; }
    }

    static Result request(Context context, AccountState owner, String path, String method, JSONObject body) {
        String route = route(path, method);
        if (route == null || "GET".equals(method) && body != null) return error(400, "invalid_studio_request");
        if (!StudioHome.current(owner)) return error(401, "authentication_required");
        HttpURLConnection connection = null;
        try {
            byte[] payload = body == null ? new byte[0] : body.toString().getBytes(StandardCharsets.UTF_8);
            if (payload.length > MAX_JSON_BYTES) return error(413, "studio_request_too_large");
            String version = appVersion(context);
            String token = NoiroAccount.studioEditorToken(owner, version);
            if (Thread.currentThread().isInterrupted() || !StudioHome.current(owner)) return error(401, "authentication_required");
            connection = (HttpURLConnection) new URL(API + route).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(8_000);
            connection.setReadTimeout(35_000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "Noiro-Android-TV/" + version);
            if (body != null) {
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(payload.length);
                try (OutputStream output = connection.getOutputStream()) { output.write(payload); }
            }
            int status = connection.getResponseCode();
            if (!StudioHome.current(owner)) return error(401, "authentication_required");
            String uid = connection.getHeaderField("X-Noiro-Stremio-Uid");
            if (uid == null) {
                if (status == 404) return error(404, "server_update_required");
                if (status == 401 || status == 403) return error(status, status == 401 ? "authentication_required" : "supporter_required");
                return error(502, "studio_service_unavailable");
            }
            if (!owner.uid.equals(uid)) return error(403, "identity_mismatch");
            if (status >= 300 && status < 400) return error(502, "studio_service_unavailable");
            try (InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                if (input == null) return error(status, "studio_service_unavailable");
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > MAX_JSON_BYTES) return error(502, "studio_response_too_large");
                    output.write(buffer, 0, count);
                }
                if (!StudioHome.current(owner)) return error(401, "authentication_required");
                Object value = output.size() == 0 ? JSONObject.NULL
                        : new JSONTokener(new String(output.toByteArray(), StandardCharsets.UTF_8)).nextValue();
                return new Result(status, value);
            }
        } catch (AccountHttp.Failure failure) {
            if ("supporter_required".equals(failure.code) || "account_link_required".equals(failure.code)) return error(403, failure.code);
            if ("authentication_required".equals(failure.code) || "identity_mismatch".equals(failure.code)) return error(401, failure.code);
            return error(503, failure.code);
        } catch (Exception unavailable) {
            return error(503, "studio_service_unavailable");
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String appVersion(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (info.versionName != null && !info.versionName.isEmpty()) return info.versionName;
        } catch (PackageManager.NameNotFoundException ignored) { }
        return NoiroAccount.APP_VERSION;
    }

    private static Result error(int status, String code) {
        JSONObject value = new JSONObject();
        try { value.put("error", code); }
        catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        return new Result(status, value);
    }
}
