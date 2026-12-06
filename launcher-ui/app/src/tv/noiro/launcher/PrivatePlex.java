package tv.noiro.launcher;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Direct client for the signed-in user's personal Plex servers. */
final class PrivatePlex {
    static final class Failure extends IOException {
        final int status;
        Failure(int status) {
            super("Plex request failed");
            this.status = status;
        }
    }

    static final class Pin {
        final long id;
        final String approvalUrl;
        Pin(long id, String approvalUrl) {
            this.id = id;
            this.approvalUrl = approvalUrl;
        }
    }

    static final class Server {
        private static final int MAX_PLAYBACK_ORIGINS = 4;
        final String id, name;
        final String token;
        final List<URI> origins;
        Server(String id, String name, String token, List<URI> origins) {
            this.id = id;
            this.name = name;
            this.token = token;
            this.origins = origins;
        }

        List<URI> playbackOrigins(URI primary) {
            if (!advertises(primary)) return Collections.emptyList();
            LinkedHashSet<URI> candidates = new LinkedHashSet<>();
            int start = origins.indexOf(primary);
            for (int offset = 0; offset < origins.size() && candidates.size() < MAX_PLAYBACK_ORIGINS; offset++) {
                URI origin = origins.get((start + offset) % origins.size());
                if (origin != null && origin.equals(secureServerOrigin(origin.toASCIIString()))) candidates.add(origin);
            }
            return new ArrayList<>(candidates);
        }

        boolean advertises(URI origin) {
            return origin != null && origins.contains(origin) && origin.equals(secureServerOrigin(origin.toASCIIString()));
        }
    }

    static final class Servers {
        final List<Server> entries;
        final int advertised, withHttps, withAuthorization;
        Servers(List<Server> entries, int advertised, int withHttps, int withAuthorization) {
            this.entries = entries;
            this.advertised = advertised;
            this.withHttps = withHttps;
            this.withAuthorization = withAuthorization;
        }
    }

    static final class Entry {
        final String key, title, type;
        Entry(String key, String title, String type) {
            this.key = key;
            this.title = title;
            this.type = type;
        }

        boolean playable() { return "movie".equals(type) || "episode".equals(type); }
    }

    static final class Stream {
        final URI origin;
        final String path, clientId, token;
        Stream(URI origin, String path, String clientId, String token) {
            this.origin = origin;
            this.path = path;
            this.clientId = clientId;
            this.token = token;
        }
    }

    private static final String PINS = "https://plex.tv/api/v2/pins";
    private static final URI RESOURCES = URI.create("https://clients.plex.tv/api/v2/resources?includeHttps=1&includeRelay=1");
    static final int PAGE_SIZE = 50;
    private final String clientId;

    PrivatePlex(String clientId) { this.clientId = clientId; }

    Pin begin() throws Exception {
        JSONObject pin = (JSONObject) json(URI.create(PINS + "?strong=true"), null, true);
        long id = pin.optLong("id");
        String code = pin.optString("code");
        if (id <= 0 || !code.matches("[A-Za-z0-9]{4,128}")) throw new IOException("Invalid Plex link");
        String url = "https://app.plex.tv/auth#?clientID=" + encode(clientId)
                + "&code=" + encode(code) + "&context%5Bdevice%5D%5Bproduct%5D=Noiro";
        return new Pin(id, url);
    }

    String poll(Pin pin) throws Exception {
        JSONObject response = (JSONObject) json(URI.create(PINS + "/" + pin.id), null, false);
        String token = response.optString("authToken", "");
        if (token.isEmpty() || response.isNull("authToken")) return null;
        if (!validToken(token)) throw new IOException("Invalid Plex session");
        return token;
    }

    Servers servers(String accountToken) throws Exception {
        Object payload = json(RESOURCES, accountToken, false);
        JSONArray resources = payload instanceof JSONArray ? (JSONArray) payload
                : container((JSONObject) payload).optJSONArray("Device");
        List<Server> servers = new ArrayList<>();
        int advertised = 0, withHttps = 0, withAuthorization = 0;
        for (int i = 0; resources != null && i < Math.min(200, resources.length()); i++) {
            JSONObject resource = resources.optJSONObject(i);
            if (resource == null || !resource.optString("provides").matches("(^|.*,)\\s*server\\s*(,.*|$)")) continue;
            advertised++;
            String serverId = resource.optString("clientIdentifier");
            if (!serverId.matches("[A-Za-z0-9_-]{8,160}")) continue;
            String token = resource.optString("accessToken");
            boolean ownerFallback = !validToken(token) && flag(resource, "owned");
            if (ownerFallback) token = accountToken;
            boolean authorized = validToken(token);
            if (authorized) withAuthorization++;
            JSONArray connections = resource.optJSONArray("connections");
            if (connections == null) connections = resource.optJSONArray("Connection");
            List<URI> local = new ArrayList<>(), remote = new ArrayList<>(), relay = new ArrayList<>();
            boolean offersHttps = false;
            for (int j = 0; connections != null && j < Math.min(12, connections.length()); j++) {
                JSONObject connection = connections.optJSONObject(j);
                if (connection == null) continue;
                URI origin = secureServerOrigin(connection.optString("uri"));
                if (origin == null) continue;
                offersHttps = true;
                // A custom HTTPS endpoint can receive its server token, but never
                // the Plex account-token fallback used for Plex-managed hosts.
                if (ownerFallback && !managedOrigin(origin)) continue;
                if (flag(connection, "relay")) relay.add(origin);
                else (flag(connection, "local") ? local : remote).add(origin);
            }
            if (offersHttps) withHttps++;
            local.addAll(remote);
            local.addAll(relay);
            if (authorized && !local.isEmpty()) {
                servers.add(new Server(serverId, resource.optString("name", "Plex server"), token, local));
            }
        }
        return new Servers(servers, advertised, withHttps, withAuthorization);
    }

    static URI secureServerOrigin(String raw) {
        try {
            URI uri = URI.create(raw);
            String host = uri.getHost();
            if (!"https".equals(uri.getScheme()) || host == null || uri.getUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !uri.getRawPath().matches("/?") || uri.getPort() == 0 || uri.getPort() > 65535) return null;
            return uri.resolve("/");
        } catch (IllegalArgumentException invalid) { return null; }
    }

    static String partPath(JSONObject media) {
        JSONArray versions = media.optJSONArray("Media");
        for (int i = 0; versions != null && i < Math.min(20, versions.length()); i++) {
            JSONObject version = versions.optJSONObject(i);
            JSONArray parts = version == null ? null : version.optJSONArray("Part");
            if (parts == null || parts.length() != 1) continue;
            JSONObject part = parts.optJSONObject(0);
            String key = part == null ? "" : part.optString("key");
            if (key.matches("/library/parts/[0-9]+/(?:[0-9]+/)?[A-Za-z0-9_.-]+")
                    && !key.endsWith("/.") && !key.endsWith("/..")) return key;
        }
        return "";
    }

    List<Entry> sections(Server server, URI origin) throws Exception {
        verifyPlaybackOrigin(server, origin);
        return entries(read(server, origin, "/library/sections").optJSONArray("Directory"), true);
    }

    private void verifyPlaybackOrigin(Server server, URI origin) throws Exception {
        if (!server.advertises(origin)) throw new IOException("Unrecognized Plex server");
        if (!managedOrigin(origin)) {
            // For custom addresses, verify the advertised PMS ID without sending a token.
            JSONObject identity = container((JSONObject) json(origin.resolve("/identity"), null, false));
            if (!server.id.equals(identity.optString("machineIdentifier"))) {
                throw new IOException("Custom Plex connection does not match the advertised server.");
            }
        }
    }

    List<Entry> page(Server server, URI origin, Entry parent, int index) throws Exception {
        String path = "library".equals(parent.type) ? "/library/sections/" + parent.key + "/all"
                : "/library/metadata/" + parent.key + "/children";
        if (index < 0 || index > 100_000) throw new IOException("Invalid Plex page");
        return entries(read(server, origin, path + "?X-Plex-Container-Start=" + index
                + "&X-Plex-Container-Size=" + PAGE_SIZE).optJSONArray("Metadata"), false);
    }

    Stream stream(Server server, URI origin, Entry item) throws Exception {
        if (!item.playable()) throw new IOException("This Plex item is not playable");
        verifyPlaybackOrigin(server, origin);
        JSONArray metadata = read(server, origin, "/library/metadata/" + item.key).optJSONArray("Metadata");
        JSONObject media = metadata == null ? null : metadata.optJSONObject(0);
        String path = media == null ? "" : partPath(media);
        if (path.isEmpty()) throw new IOException("No supported direct-play media part");
        return new Stream(origin, path, clientId, server.token);
    }

    private static List<Entry> entries(JSONArray data, boolean sections) {
        List<Entry> items = new ArrayList<>();
        for (int i = 0; data != null && i < Math.min(250, data.length()); i++) {
            JSONObject row = data.optJSONObject(i);
            if (row == null) continue;
            String key = row.optString(sections ? "key" : "ratingKey");
            String type = row.optString("type");
            if (!key.matches("[0-9]{1,18}")) continue;
            if (!(type.equals("movie") || type.equals("show") ||
                    (!sections && (type.equals("season") || type.equals("episode"))))) continue;
            String title = row.optString("title", "Untitled");
            items.add(new Entry(key, title, sections ? "library" : type));
        }
        return items;
    }

    private JSONObject read(Server server, URI origin, String path) throws Exception {
        if (!server.origins.contains(origin)) throw new IOException("Unrecognized Plex server");
        return container((JSONObject) json(origin.resolve(path), server.token, false));
    }

    static boolean validToken(String token) {
        return token != null && !token.equals("null") && token.matches("[a-zA-Z0-9._~=-]{1,4096}");
    }

    private static boolean flag(JSONObject row, String key) {
        return row.optBoolean(key) || "1".equals(row.optString(key));
    }

    private static boolean managedOrigin(URI origin) {
        String host = origin.getHost().toLowerCase(Locale.ROOT);
        return host.endsWith(".plex.direct") || host.endsWith(".plex.tv");
    }

    private static JSONObject container(JSONObject value) throws IOException {
        JSONObject result = value.optJSONObject("MediaContainer");
        if (result == null) throw new IOException("Unexpected Plex response");
        return result;
    }

    private Object json(URI uri, String token, boolean post) throws Exception {
        HttpURLConnection connection = connect(uri, clientId, token);
        try {
            connection.setRequestProperty("Accept", "application/json");
            if (post) connection.setRequestMethod("POST");
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new Failure(status);
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] chunk = new byte[8192];
                int size;
                while ((size = input.read(chunk)) != -1) {
                    if (bytes.size() + size > 2_000_000) throw new IOException("Plex response too large");
                    bytes.write(chunk, 0, size);
                }
                return new JSONTokener(bytes.toString("UTF-8")).nextValue();
            }
        } finally { connection.disconnect(); }
    }

    static HttpURLConnection connect(URI uri, String clientId, String token) throws IOException {
        if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null) throw new IOException("Expected Plex HTTPS");
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("X-Plex-Client-Identifier", clientId);
        connection.setRequestProperty("X-Plex-Product", "Noiro");
        connection.setRequestProperty("X-Plex-Platform", "Android TV");
        if (token != null) {
            if (!validToken(token)) throw new IOException("Invalid Plex authorization");
            connection.setRequestProperty("X-Plex-Token", token);
        }
        return connection;
    }

    private static String encode(String value) throws java.io.UnsupportedEncodingException {
        return URLEncoder.encode(value, "UTF-8");
    }
}
