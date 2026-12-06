package tv.noiro.launcher;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Native-account transport with a build-time HTTPS origin, bounded JSON, and sanitized errors. */
final class NoiroIdentityHttp {
    private static final String BASE = BuildConfig.NOIRO_ACCOUNT_API_BASE;

    static final class Failure extends Exception {
        final String code;
        Failure(String code) { super(code); this.code = code; }
    }

    static JSONObject call(String operation, JSONObject body, String bearer) throws Failure {
        if (!operation.equals("capabilities") && !operation.equals("login")
                && !operation.equals("me") && !operation.equals("logout")) throw new Failure("invalid_request");
        if ((operation.equals("login") || operation.equals("logout")) != (body != null))
            throw new Failure("invalid_request");
        if (!bearer.isEmpty() && !bearer.matches("nna1_[A-Za-z0-9_-]{43}"))
            throw new Failure("authentication_required");
        if ((operation.equals("me") || operation.equals("logout")) != !bearer.isEmpty())
            throw new Failure("invalid_request");
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(BASE + operation).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(12000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Cache-Control", "no-store");
            connection.setRequestProperty("User-Agent", "Noiro-Android-TV/NativeAccountV1");
            if (!bearer.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + bearer);
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > 8192) throw new Failure("invalid_request");
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (java.io.OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            }
            int status = connection.getResponseCode();
            if (status == 401) throw new Failure(operation.equals("login") ? "invalid_credentials" : "authentication_required");
            if (status == 429) throw new Failure("rate_limited");
            if (status == 404 || status == 503) throw new Failure("native_account_unavailable");
            if (status < 200 || status >= 300) throw new Failure(status == 400 ? "invalid_request" : "service_unavailable");
            String contentType = connection.getContentType();
            if (contentType == null || !contentType.toLowerCase(java.util.Locale.ROOT).startsWith("application/json"))
                throw new Failure("service_unavailable");
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int length;
                while ((length = input.read(buffer)) != -1) {
                    if (output.size() + length > 65536) throw new Failure("service_unavailable");
                    output.write(buffer, 0, length);
                }
                return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            }
        } catch (Failure failure) {
            throw failure;
        } catch (Exception unavailable) {
            throw new Failure("service_unavailable");
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
