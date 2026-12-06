package tv.noiro.launcher;

import android.content.Context;
import android.content.pm.PackageManager;

/** Installed app identity is separate from the shared launcher implementation and cloud protocol. */
final class AppIdentity {
    private AppIdentity() {}

    static boolean standalone(Context context) {
        return appFirst(context) || "tv.noiro.androidtv.accounttest".equals(context.getPackageName());
    }

    static boolean appFirst(Context context) {
        String packageName = context.getPackageName();
        return "tv.noiro.androidtv".equals(packageName)
                || "tv.noiro.androidtv.appfirstqa".equals(packageName)
                || "tv.noiro.androidtv.listingcaptureqa".equals(packageName);
    }

    static String name(Context context) {
        return context.getString(R.string.app_name);
    }

    static String versionName(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException unavailable) {
            return "";
        }
    }
}
