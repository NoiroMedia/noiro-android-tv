package tv.noiro.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Separate Android Keystore storage: never reads or rewrites the existing Stremio vault. */
final class NoiroIdentityVault implements NoiroIdentitySession.Persistence {
    private static final String ALIAS = "NoiroNativeIdentityV1" + BuildConfig.NOIRO_ACCOUNT_STORAGE_SUFFIX;
    private static final byte[] AAD = ("noiro-native-account-v1" + BuildConfig.NOIRO_ACCOUNT_STORAGE_SUFFIX)
            .getBytes(StandardCharsets.UTF_8);
    private final SharedPreferences preferences;

    NoiroIdentityVault(Context context) {
        // A lab update uses the same isolated package but must never restore a
        // production-origin session. Ordinary variants retain their exact names.
        preferences = context.getSharedPreferences("noiro_native_identity_encrypted_v1"
                + BuildConfig.NOIRO_ACCOUNT_STORAGE_SUFFIX, Context.MODE_PRIVATE);
    }

    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    @Override public NoiroIdentityState load() {
        try {
            String encrypted = preferences.getString("cipher", ""), iv = preferences.getString("iv", "");
            if (encrypted.isEmpty() || iv.isEmpty() || encrypted.length() > 16384 || iv.length() > 64)
                return NoiroIdentityState.EMPTY;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            cipher.updateAAD(AAD);
            JSONObject value = new JSONObject(new String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), StandardCharsets.UTF_8));
            NoiroIdentityState result = new NoiroIdentityState(value.optString("token"), value.optString("userId"),
                    value.optString("email"), value.optString("username"), value.optString("displayName"), value.optLong("expiresAt"));
            return result.valid(System.currentTimeMillis() / 1000L) ? result : NoiroIdentityState.EMPTY;
        } catch (Exception unreadable) {
            return NoiroIdentityState.EMPTY;
        }
    }

    @Override public void save(NoiroIdentityState state) throws Exception {
        JSONObject value = new JSONObject().put("token", state.token).put("userId", state.userId)
                .put("email", state.email).put("username", state.username)
                .put("displayName", state.displayName).put("expiresAt", state.expiresAt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        cipher.updateAAD(AAD);
        byte[] encrypted = cipher.doFinal(value.toString().getBytes(StandardCharsets.UTF_8));
        if (!preferences.edit().putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .putString("cipher", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit())
            throw new IOException("account_storage_failed");
    }

    @Override public void clear() throws IOException {
        if (!preferences.edit().clear().commit()) throw new IOException("account_storage_failed");
    }
}
