package tv.noiro.launcher;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSourceException;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpUtil;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Delivers one progressive Plex media part with an authorization header scoped to that exact URI. */
@UnstableApi
final class PrivatePlexDataSource extends BaseDataSource {
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)",
            Pattern.CASE_INSENSITIVE);
    private static final int RANGE_NOT_SATISFIABLE = 416;

    private final PrivatePlex.Stream stream;
    private final URI endpoint;
    private final Uri mediaUri;
    private HttpURLConnection connection;
    private InputStream input;
    private long remaining;
    private boolean opened, lengthKnown;

    PrivatePlexDataSource(PrivatePlex.Stream stream) {
        super(true);
        URI origin = stream == null || stream.origin == null
                ? null : PrivatePlex.secureServerOrigin(stream.origin.toASCIIString());
        if (origin == null || stream.path == null || stream.path.length() > 512
                || !stream.path.matches("/library/parts/[0-9]+/(?:[0-9]+/)?[A-Za-z0-9_.-]+")
                || stream.path.endsWith("/.") || stream.path.endsWith("/..")
                || !PrivatePlex.validToken(stream.token)) {
            throw new IllegalArgumentException("Invalid Plex direct-play source");
        }
        this.stream = stream;
        endpoint = origin.resolve(stream.path);
        mediaUri = Uri.parse(endpoint.toASCIIString());
    }

    @Override public long open(DataSpec request) throws IOException {
        if (connection != null || !mediaUri.toString().equals(request.uri.toString())
                || request.httpMethod != DataSpec.HTTP_METHOD_GET || request.httpBody != null
                || request.length != C.LENGTH_UNSET && request.position > Long.MAX_VALUE - (request.length - 1)) {
            throw new IOException("Invalid Plex direct-play request");
        }
        transferInitializing(request);
        try {
            connection = PrivatePlex.connect(endpoint, stream.clientId, stream.token);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept-Encoding", "identity");
            String range = HttpUtil.buildRangeRequestHeader(request.position, request.length);
            if (range != null) connection.setRequestProperty("Range", range);

            int status = connection.getResponseCode();
            String responseRange = connection.getHeaderField("Content-Range");
            if (status == RANGE_NOT_SATISFIABLE) {
                long size = HttpUtil.getDocumentSize(responseRange);
                if (size == C.LENGTH_UNSET || size != request.position)
                    throw new DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
                remaining = 0;
                lengthKnown = true;
            } else {
                if (status != HttpURLConnection.HTTP_OK && status != HttpURLConnection.HTTP_PARTIAL)
                    throw new PrivatePlex.Failure(status);
                String encoding = connection.getHeaderField("Content-Encoding");
                if (encoding != null && !encoding.toLowerCase(Locale.ROOT).equals("identity"))
                    throw new IOException("Unsupported Plex media encoding");
                long available = connection.getHeaderFieldLong("Content-Length", C.LENGTH_UNSET);
                if (status == HttpURLConnection.HTTP_PARTIAL) {
                    long partial = rangeLength(responseRange, request.position);
                    if (available != C.LENGTH_UNSET && available != partial)
                        throw new IOException("Inconsistent Plex media length");
                    available = partial;
                } else if (request.position != 0) {
                    throw new IOException("Plex server did not honor the seek request");
                }
                lengthKnown = available != C.LENGTH_UNSET;
                remaining = available == C.LENGTH_UNSET ? request.length
                        : request.length == C.LENGTH_UNSET ? available : Math.min(request.length, available);
                input = connection.getInputStream();
            }
            opened = true;
            transferStarted(request);
            return request.length == C.LENGTH_UNSET ? remaining : request.length;
        } catch (IOException | RuntimeException failure) {
            try { close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static long rangeLength(String header, long position) throws IOException {
        Matcher match = CONTENT_RANGE.matcher(header == null ? "" : header);
        if (!match.matches()) throw new IOException("Missing Plex media range");
        try {
            long start = Long.parseLong(match.group(1));
            long end = Long.parseLong(match.group(2));
            String total = match.group(3);
            if (start != position || end < start || end == Long.MAX_VALUE
                    || !"*".equals(total) && Long.parseLong(total) <= end)
                throw new IOException("Invalid Plex media range");
            return end - start + 1;
        } catch (NumberFormatException invalid) {
            throw new IOException("Invalid Plex media range");
        }
    }

    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (remaining == 0) return C.RESULT_END_OF_INPUT;
        if (input == null) throw new IOException("Plex media source is closed");
        int limit = remaining == C.LENGTH_UNSET ? length : (int) Math.min(length, remaining);
        int count = input.read(buffer, offset, limit);
        if (count == C.RESULT_END_OF_INPUT) {
            if (lengthKnown && remaining > 0) throw new EOFException("Plex media ended early");
            remaining = 0;
        } else {
            if (remaining != C.LENGTH_UNSET) remaining -= count;
            bytesTransferred(count);
        }
        return count;
    }

    @Override public Uri getUri() { return opened ? mediaUri : null; }

    @Override public void close() throws IOException {
        try {
            if (input != null) input.close();
        } finally {
            input = null;
            if (connection != null) connection.disconnect();
            connection = null;
            remaining = 0;
            lengthKnown = false;
            if (opened) {
                opened = false;
                transferEnded();
            }
        }
    }
}
