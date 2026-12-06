package tv.noiro.launcher;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

/** Device-local restricted mode and adult-approved playback identities. */
final class KidsProfileStore {
    enum Result {
        OK, INVALID_PIN, WRONG_PIN, LOCKED, NOT_CONFIGURED, ALREADY_CONFIGURED,
        INVALID_ENTRY, LIMIT_REACHED, KIDS_ACTIVE, STORAGE_ERROR
    }

    private static final Object FILE_LOCK = new Object();
    private static final Object MUTATIONS = new Object();
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "tv.noiro.kids.profile.v1";
    private static final String INITIALIZED_ALIAS = "tv.noiro.kids.profile.initialized.v1";
    private static final String STATE_DOMAIN = "noiro-kids-state-v1";
    private static final String PIN_DOMAIN = "noiro-kids-pin-v1";
    private static final int FILE_LIMIT = 128 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Context context;
    private final AtomicFile file;

    KidsProfileStore(Context context) {
        this.context = context.getApplicationContext();
        file = new AtomicFile(new File(this.context.getNoBackupFilesDir(), "noiro-kids-profile.json"));
    }

    boolean active() {
        try { return read().active; }
        catch (Exception invalid) { return true; }
    }

    boolean configured() {
        try { return read().configured(); }
        catch (Exception invalid) { return false; }
    }

    List<KidsProfilePolicy.Entry> approved() {
        try { return Collections.unmodifiableList(read().entries); }
        catch (Exception invalid) { return Collections.emptyList(); }
    }

    boolean permitsWhileActive(String type, String videoId) {
        String id = KidsProfilePolicy.videoId(type, videoId);
        if (id == null) return false;
        try {
            State state = read();
            return state.active && state.entryIndex(type, id) >= 0;
        } catch (Exception invalid) { return false; }
    }

    long retryAfterMillis() {
        try { return remaining(read().retry); }
        catch (Exception invalid) { return 0; }
    }

    Result createPin(char[] pin) {
        if (!KidsProfilePolicy.validPin(pin)) return Result.INVALID_PIN;
        synchronized (MUTATIONS) {
            try {
                State state = read();
                if (state.configured()) return Result.ALREADY_CONFIGURED;
                if (state.key == null) state.key = createKey(KEY_ALIAS);
                installPin(state, pin);
                write(state);
                markInitialized();
                return Result.OK;
            } catch (Exception unavailable) { return Result.STORAGE_ERROR; }
        }
    }

    Result enter() {
        synchronized (MUTATIONS) {
            try {
                State state = read();
                if (!state.configured()) return Result.NOT_CONFIGURED;
                if (!state.active) {
                    // Ensure a missing file will stay restricted even after a crash or relaunch.
                    markInitialized();
                    state.active = true;
                    write(state);
                }
                return Result.OK;
            } catch (Exception unavailable) { return Result.STORAGE_ERROR; }
        }
    }

    Result leave(char[] pin) {
        return authenticate(pin, state -> {
            state.active = false;
            return Result.OK;
        });
    }

    Result changePin(char[] oldPin, char[] newPin) {
        if (!KidsProfilePolicy.validPin(newPin)) return Result.INVALID_PIN;
        return authenticate(oldPin, state -> {
            installPin(state, newPin);
            return Result.OK;
        });
    }

    Result removeProfile(char[] pin) {
        return authenticate(pin, state -> {
            if (state.active) return Result.KIDS_ACTIVE;
            state.salt = state.proof = new byte[0];
            state.entries.clear();
            // Keep the authenticated empty state so a missing or altered file cannot reset restrictions.
            return Result.OK;
        });
    }

    Result approve(char[] pin, String type, String videoId, String name) {
        KidsProfilePolicy.Entry entry = KidsProfilePolicy.entry(type, videoId, name);
        if (entry == null) return Result.INVALID_ENTRY;
        return authenticate(pin, state -> {
            int index = state.entryIndex(entry.type, entry.videoId);
            if (index >= 0) state.entries.set(index, entry);
            else if (state.entries.size() >= KidsProfilePolicy.ENTRY_LIMIT) return Result.LIMIT_REACHED;
            else state.entries.add(entry);
            return Result.OK;
        });
    }

    Result remove(char[] pin, String type, String videoId) {
        String id = KidsProfilePolicy.videoId(type, videoId);
        if (id == null) return Result.INVALID_ENTRY;
        return authenticate(pin, state -> {
            int index = state.entryIndex(type, id);
            if (index >= 0) state.entries.remove(index);
            return Result.OK;
        });
    }

    private interface Change {
        Result apply(State state) throws GeneralSecurityException;
    }

    private Result authenticate(char[] pin, Change change) {
        synchronized (MUTATIONS) {
            try {
                State state = read();
                if (!state.configured()) return Result.NOT_CONFIGURED;
                if (remaining(state.retry) > 0) return Result.LOCKED;
                if (!KidsProfilePolicy.validPin(pin)) return Result.INVALID_PIN;
                byte[] candidate = pinProof(state.key, pin, state.salt);
                boolean matches;
                try { matches = MessageDigest.isEqual(candidate, state.proof); }
                finally { Arrays.fill(candidate, (byte) 0); }
                if (!matches) {
                    state.retry = state.retry.rejected(System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot());
                    write(state);
                    return remaining(state.retry) > 0 ? Result.LOCKED : Result.WRONG_PIN;
                }
                state.retry = KidsProfilePolicy.Retry.NONE;
                Result result = change.apply(state);
                // A disk failure must not allow uncounted verification attempts.
                write(state);
                return result;
            } catch (Exception unavailable) { return Result.STORAGE_ERROR; }
        }
    }

    private long remaining(KidsProfilePolicy.Retry retry) {
        if (retry.failures < 5) return 0;
        return retry.remaining(System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot());
    }

    private int boot() {
        try { return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1); }
        catch (RuntimeException unavailable) { return -1; }
    }

    private static void installPin(State state, char[] pin) throws GeneralSecurityException {
        state.salt = new byte[KidsProfilePolicy.SALT_BYTES];
        RANDOM.nextBytes(state.salt);
        state.proof = pinProof(state.key, pin, state.salt);
    }

    private static byte[] pinProof(SecretKey key, char[] pin, byte[] salt) throws GeneralSecurityException {
        byte[] hash = KidsProfilePolicy.derivePin(pin, salt);
        try { return sign(key, PIN_DOMAIN, hash); }
        finally { Arrays.fill(hash, (byte) 0); }
    }

    private static KeyStore openKeyStore() throws Exception {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        return store;
    }

    private static SecretKey readKey(KeyStore store) throws Exception {
        Key key = store.getKey(KEY_ALIAS, null);
        if (key == null || key instanceof SecretKey) return (SecretKey) key;
        throw new GeneralSecurityException("Invalid profile key");
    }

    private static SecretKey createKey(String alias) throws GeneralSecurityException {
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setDigests(KeyProperties.DIGEST_SHA256).setKeySize(256).build());
        return generator.generateKey();
    }

    private static void markInitialized() throws Exception {
        if (!openKeyStore().containsAlias(INITIALIZED_ALIAS)) createKey(INITIALIZED_ALIAS);
    }

    private static byte[] sign(SecretKey key, String domain, byte[] value) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        mac.update(domain.getBytes(StandardCharsets.US_ASCII));
        mac.update((byte) 0);
        return mac.doFinal(value);
    }

    private State read() throws Exception {
        synchronized (FILE_LOCK) { return readLocked(); }
    }

    private State readLocked() throws Exception {
        byte[] record;
        try { record = readFile(); }
        catch (FileNotFoundException missing) {
            KeyStore store = openKeyStore();
            if (file.getBaseFile().exists() || store.containsAlias(INITIALIZED_ALIAS)) throw missing;
            // A first save may fail after generating the key. Reuse it on retry;
            // only a committed initial profile creates the initialized marker.
            return new State(readKey(store));
        }
        SecretKey key = readKey(openKeyStore());
        if (key == null) throw new GeneralSecurityException("Profile key missing");
        JSONObject envelope = new JSONObject(new String(record, StandardCharsets.UTF_8));
        byte[] body = Base64.getDecoder().decode(envelope.getString("body"));
        byte[] signature = Base64.getDecoder().decode(envelope.getString("mac"));
        if (!MessageDigest.isEqual(signature, sign(key, STATE_DOMAIN, body)))
            throw new GeneralSecurityException("Invalid profile state");
        return State.decode(key, new JSONObject(new String(body, StandardCharsets.UTF_8)));
    }

    private byte[] readFile() throws IOException {
        try (FileInputStream input = file.openRead(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int length;
            while ((length = input.read(buffer)) != -1) {
                if (output.size() + length > FILE_LIMIT) throw new IOException("Profile file too large");
                output.write(buffer, 0, length);
            }
            return output.toByteArray();
        }
    }

    private void write(State state) throws Exception {
        synchronized (FILE_LOCK) { writeLocked(state); }
    }

    private void writeLocked(State state) throws Exception {
        byte[] body = state.encode().toString().getBytes(StandardCharsets.UTF_8);
        Base64.Encoder base64 = Base64.getEncoder();
        byte[] record = new JSONObject().put("body", base64.encodeToString(body))
                .put("mac", base64.encodeToString(sign(state.key, STATE_DOMAIN, body)))
                .toString().getBytes(StandardCharsets.UTF_8);
        if (record.length > FILE_LIMIT) throw new IOException("Profile file too large");
        FileOutputStream output = file.startWrite();
        try {
            output.write(record);
            output.getFD().sync();
        } catch (IOException failure) {
            file.failWrite(output);
            throw failure;
        }
        file.finishWrite(output);
        if (!MessageDigest.isEqual(record, readFile())) throw new IOException("Profile could not be saved");
    }

    private static final class State {
        SecretKey key;
        boolean active;
        byte[] salt = new byte[0], proof = new byte[0];
        KidsProfilePolicy.Retry retry = KidsProfilePolicy.Retry.NONE;
        final List<KidsProfilePolicy.Entry> entries = new ArrayList<>();

        State(SecretKey key) { this.key = key; }
        boolean configured() { return proof.length != 0; }

        int entryIndex(String type, String id) {
            for (int i = 0; i < entries.size(); i++) {
                KidsProfilePolicy.Entry entry = entries.get(i);
                if (entry.type.equals(type) && entry.videoId.equals(id)) return i;
            }
            return -1;
        }

        JSONObject encode() throws JSONException {
            JSONArray approved = new JSONArray();
            for (KidsProfilePolicy.Entry entry : entries)
                approved.put(new JSONObject().put("type", entry.type).put("videoId", entry.videoId).put("name", entry.name));
            Base64.Encoder base64 = Base64.getEncoder();
            return new JSONObject().put("version", 1).put("active", active)
                    .put("salt", base64.encodeToString(salt)).put("proof", base64.encodeToString(proof))
                    .put("failures", retry.failures).put("wall", retry.wall).put("elapsed", retry.elapsed).put("boot", retry.boot)
                    .put("approved", approved);
        }

        static State decode(SecretKey key, JSONObject value) throws JSONException {
            if (value.getInt("version") != 1 || !(value.get("active") instanceof Boolean))
                throw new JSONException("Invalid profile format");
            State state = new State(key);
            state.active = value.getBoolean("active");
            Base64.Decoder base64 = Base64.getDecoder();
            state.salt = base64.decode(value.getString("salt"));
            state.proof = base64.decode(value.getString("proof"));
            if (state.configured() ? state.salt.length != KidsProfilePolicy.SALT_BYTES
                    || state.proof.length != KidsProfilePolicy.HASH_BYTES : state.active || state.salt.length != 0)
                throw new JSONException("Invalid profile verifier");
            state.retry = new KidsProfilePolicy.Retry(value.getInt("failures"), value.getLong("wall"),
                    value.getLong("elapsed"), value.getInt("boot"));
            JSONArray approved = value.getJSONArray("approved");
            if (approved.length() > KidsProfilePolicy.ENTRY_LIMIT
                    || !state.configured() && (approved.length() != 0 || state.retry.failures != 0))
                throw new JSONException("Invalid profile entries");
            for (int i = 0; i < approved.length(); i++) {
                JSONObject item = approved.getJSONObject(i);
                KidsProfilePolicy.Entry entry = KidsProfilePolicy.entry(item.getString("type"),
                        item.getString("videoId"), item.getString("name"));
                if (entry == null || state.entryIndex(entry.type, entry.videoId) != -1)
                    throw new JSONException("Invalid profile entry");
                state.entries.add(entry);
            }
            return state;
        }
    }
}
