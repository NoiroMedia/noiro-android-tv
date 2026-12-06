package tv.noiro.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** A TV-only preference. The server remains responsible for which Plex rows are available. */
final class PlexRowVisibility {
    private static final String FILE = "plex-home-visibility";
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_.:-]{1,160}");
    private static final Pattern PROFILE = Pattern.compile("main|[a-f0-9]{32}");

    private PlexRowVisibility() {}

    static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    static Set<String> hidden(Context context, AccountState owner, String profile) {
        if (!owner.signedIn() || !PROFILE.matcher(profile).matches()) return Collections.emptySet();
        return new HashSet<>(preferences(context).getStringSet(key(owner, profile), Collections.emptySet()));
    }

    static boolean setVisible(Context context, AccountState owner, String profile, String id, boolean visible) {
        synchronized (NoiroAccount.class) {
            if (!validId(id) || !PROFILE.matcher(profile).matches() || !StudioHome.current(owner)
                    || !NoiroAccount.ready() || !profile.equals(StudioHome.selection(context, owner))) return false;
            Set<String> hidden = hidden(context, owner, profile);
            if (visible) hidden.remove(id);
            else hidden.add(id);
            SharedPreferences.Editor editor = preferences(context).edit();
            String key = key(owner, profile);
            if (hidden.isEmpty()) editor.remove(key);
            else editor.putStringSet(key, hidden);
            editor.apply();
            return true;
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    private static String key(AccountState owner, String profile) {
        return owner.uid + ":" + profile;
    }
}
