package tv.noiro.launcher;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

final class KidsMode implements Application.ActivityLifecycleCallbacks {
    static boolean active(Context context) {
        return AppIdentity.appFirst(context) && new KidsProfileStore(context).active();
    }

    static boolean redirectHome(Activity home) {
        if (!active(home)) return false;
        openKids(home);
        home.finish();
        return true;
    }

    static void restartHome(Activity from) {
        ActivityManager manager = from.getSystemService(ActivityManager.class);
        if (manager != null) {
            for (ActivityManager.AppTask task : manager.getAppTasks()) {
                try {
                    if (task.getTaskInfo().id != from.getTaskId()) task.finishAndRemoveTask();
                } catch (IllegalArgumentException alreadyGone) {
                    // Android may discard a stopped task while we are walking its snapshot.
                }
            }
        }
        from.startActivity(new Intent(from, HomeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        from.finish();
    }

    static boolean blockAdultScreen(Activity activity) {
        if (activity instanceof HomeActivity || activity instanceof KidsActivity
                || activity instanceof KidsPlaybackActivity || !active(activity)) return false;
        if (!activity.isFinishing()) {
            // Open the Kids root in the main task, never above a retained adult screen.
            activity.startActivity(new Intent(activity, HomeActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            activity.finish();
        }
        return true;
    }

    private static void openKids(Activity from) {
        from.startActivity(new Intent(from, KidsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    @Override public void onActivityCreated(Activity a, Bundle state) { blockAdultScreen(a); }
    @Override public void onActivityStarted(Activity a) { blockAdultScreen(a); }
    @Override public void onActivityResumed(Activity a) { blockAdultScreen(a); }
    @Override public void onActivityPaused(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle state) {}
    @Override public void onActivityDestroyed(Activity a) {}
}
