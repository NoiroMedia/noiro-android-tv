package tv.noiro.launcher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Status and manual viewing sync for the verified Stremio owner's Main profile. */
final class ViewingSync {
    private static final int MAX_UPLOAD_BATCHES = 5;

    private ViewingSync() {}

    enum Result { REFRESHED, PARTIAL, UNAVAILABLE, CANCELLED }
    enum Status { AVAILABLE, NOT_CONNECTED, DISABLED, RECONNECT, UNAVAILABLE, UNKNOWN }

    enum Source {
        NOIRO("noiro", "Noiro"), STREMIO("stremio", "Stremio"), WETRAKR("wetrakr", "WeTrakr"),
        TRAKT("trakt", "Trakt"), SIMKL("simkl", "Simkl"), MDBLIST("mdblist", "MDBList");

        final String id, label;
        Source(String id, String label) { this.id = id; this.label = label; }

        static Source find(String id) {
            for (Source source : values()) if (source.id.equals(id)) return source;
            return null;
        }

        boolean optional() { return this != NOIRO && this != STREMIO; }
    }

    static final class Report {
        final Result result;
        final boolean readOnly, uploadUnconfirmed;
        final int pending;
        final Map<Source, Status> sources;

        Report(Result result, boolean readOnly, boolean uploadUnconfirmed, int pending, Map<Source, Status> sources) {
            this.result = result;
            this.readOnly = readOnly;
            this.uploadUnconfirmed = uploadUnconfirmed;
            this.pending = pending;
            this.sources = Collections.unmodifiableMap(sources);
        }
    }

    static boolean signedIn(AccountState owner) {
        return owner.signedIn() && LoginPolicy.validUid(owner.uid);
    }

    private static boolean current(AccountState owner, BooleanSupplier active) {
        return active.getAsBoolean() && signedIn(owner) && NoiroAccount.current().owns(owner.authKey, owner.uid);
    }

    static Report now(AccountState owner, BooleanSupplier active) { return query(owner, active, false); }

    static Report check(AccountState owner, BooleanSupplier active) { return query(owner, active, true); }

    private static Report query(AccountState owner, BooleanSupplier active, boolean readOnly) {
        Map<Source, Status> sources = new EnumMap<>(Source.class);
        BooleanSupplier permitted = () -> current(owner, active);
        if (!permitted.getAsBoolean()) return new Report(Result.CANCELLED, readOnly, false, -1, sources);
        if (!NoiroAccount.ready()) return new Report(Result.UNAVAILABLE, readOnly, false, -1, sources);

        boolean uploadUnconfirmed = false;
        if (!readOnly) {
            for (int batch = 0; batch < MAX_UPLOAD_BATCHES && permitted.getAsBoolean() && NoiroAccount.ready(); batch++) {
                try {
                    if (WatchProgress.flushBatch(owner, active) == 0) break;
                } catch (Exception pending) {
                    uploadUnconfirmed = true;
                    break;
                }
            }
        }

        if (!permitted.getAsBoolean()) return new Report(Result.CANCELLED, readOnly, false, -1, sources);
        int pending = -1;
        try { pending = WatchProgress.pendingCount(owner); }
        catch (Exception unavailable) { /* The cloud read is independent of local storage. */ }
        if (!permitted.getAsBoolean()) return new Report(Result.CANCELLED, readOnly, false, -1, sources);
        if (!NoiroAccount.ready()) return new Report(Result.UNAVAILABLE, readOnly, uploadUnconfirmed, pending, sources);

        try {
            JSONObject feed = NoiroAccount.progress(null, owner, permitted);
            if (!permitted.getAsBoolean()) return new Report(Result.CANCELLED, readOnly, false, -1, sources);
            JSONArray rawSources = feed.optJSONArray("sources");
            if (!NoiroAccount.ready() || !owner.uid.equals(feed.optString("stremioUid"))
                    || !"main".equals(feed.optString("profile")) || feed.optJSONArray("items") == null
                    || rawSources == null)
                return new Report(Result.UNAVAILABLE, readOnly, uploadUnconfirmed, pending, sources);

            boolean partial = rawSources.length() > Source.values().length
                    || !readOnly && (uploadUnconfirmed || pending != 0);
            for (int i = 0; i < Math.min(rawSources.length(), Source.values().length); i++) {
                JSONObject item = rawSources.optJSONObject(i);
                Source source = item == null ? null : Source.find(item.optString("source"));
                if (source == null || sources.containsKey(source)) { partial = true; continue; }
                Status status = sourceStatus(source, item);
                sources.put(source, status);
                if (unavailable(status)) partial = true;
            }
            if (!sources.containsKey(Source.NOIRO) || !sources.containsKey(Source.STREMIO)) partial = true;
            return new Report(partial ? Result.PARTIAL : Result.REFRESHED, readOnly, uploadUnconfirmed, pending, sources);
        } catch (Exception unavailable) {
            if (!permitted.getAsBoolean()) return new Report(Result.CANCELLED, readOnly, false, -1, sources);
            return new Report(Result.UNAVAILABLE, readOnly, uploadUnconfirmed, pending, sources);
        }
    }

    static boolean sourceUnavailable(JSONObject item) {
        if (item == null) return true;
        Source source = Source.find(item.optString("source"));
        return source == null || unavailable(sourceStatus(source, item));
    }

    private static boolean unavailable(Status status) {
        return status == Status.RECONNECT || status == Status.UNAVAILABLE || status == Status.UNKNOWN;
    }

    private static Status sourceStatus(Source source, JSONObject item) {
        String status = item.optString("status"), error = item.optString("error");
        if ("available".equals(status) || "ok".equals(status)) return Status.AVAILABLE;
        if (!"unavailable".equals(status)) return Status.UNKNOWN;
        if (source.optional() && (source.id + "_not_connected").equals(error)) return Status.NOT_CONNECTED;
        if (source.optional() && (source.id + "_disabled").equals(error)) return Status.DISABLED;
        if ((source.id + "_reconnect_required").equals(error)
                || (source.id + "_account_changed").equals(error)
                || source == Source.STREMIO && ("stremio_auth_failed".equals(error)
                || "stremio_identity_changed".equals(error))) return Status.RECONNECT;
        return Status.UNAVAILABLE;
    }
}
