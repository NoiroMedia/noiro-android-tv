package tv.noiro.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Local Plex session backed by a distinct Android Keystore key. */
final class PrivatePlexVault {
    private static final String ALIAS = "NoiroPrivatePlexV1";
    private static final String FILE = "noiro_private_plex_v1";
    private static final Object LOCK = new Object();
    private final SharedPreferences preferences;

    PrivatePlexVault(Context context) {
        preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    String clientId() throws IOException {
        synchronized (LOCK) {
            String existing = preferences.getString("client_id", "");
            if (validClientId(existing)) return existing;
            String generated = UUID.randomUUID().toString().replace("-", "");
            if (!preferences.edit().putString("client_id", generated).commit()) throw storageError();
            return generated;
        }
    }

    String load() {
        synchronized (LOCK) {
            byte[] plaintext = null;
            try {
                String id = preferences.getString("client_id", "");
                String encrypted = preferences.getString("ciphertext", "");
                String encodedIv = preferences.getString("iv", "");
                if (!validClientId(id) || encrypted.isEmpty() || encrypted.length() > 8192
                        || encodedIv.length() != 16) return "";
                byte[] iv = Base64.decode(encodedIv, Base64.NO_WRAP);
                SecretKey key = key(false);
                if (iv.length != 12 || key == null) return "";
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
                cipher.updateAAD(aad(id));
                plaintext = cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP));
                String token = new String(plaintext, StandardCharsets.UTF_8);
                return PrivatePlex.validToken(token) ? token : "";
            } catch (Exception unavailable) {
                return "";
            } finally {
                if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
            }
        }
    }

    void save(String token) throws Exception {
        if (!PrivatePlex.validToken(token)) throw storageError();
        synchronized (LOCK) {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            cipher.updateAAD(aad(clientId()));
            byte[] plaintext = token.getBytes(StandardCharsets.UTF_8);
            try {
                String encrypted = Base64.encodeToString(cipher.doFinal(plaintext), Base64.NO_WRAP);
                String iv = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP);
                if (!preferences.edit().putString("ciphertext", encrypted).putString("iv", iv).commit())
                    throw storageError();
            } finally {
                Arrays.fill(plaintext, (byte) 0);
            }
        }
    }

    void clear() throws IOException {
        synchronized (LOCK) {
            if (!preferences.edit().remove("ciphertext").remove("iv").commit()) throw storageError();
        }
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        if (!create) return null;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    private static byte[] aad(String id) {
        return (FILE + ":" + id).getBytes(StandardCharsets.UTF_8);
    }

    private static boolean validClientId(String id) {
        return id != null && id.matches("[a-f0-9]{32}");
    }

    private static IOException storageError() { return new IOException("Could not save the Plex connection"); }
}
