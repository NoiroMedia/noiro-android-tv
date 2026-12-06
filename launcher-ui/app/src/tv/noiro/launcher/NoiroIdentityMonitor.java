package tv.noiro.launcher;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/** Revalidates native sessions while the app is foregrounded; outages never become logout. */
final class NoiroIdentityMonitor implements Application.ActivityLifecycleCallbacks {
    private final Handler main = new Handler(Looper.getMainLooper());
    private Activity foreground;
    private boolean checking;
    private final Runnable check = this::tick;

    private void tick() {
        if (foreground == null || foreground.isFinishing() || foreground.isDestroyed() || KidsMode.active(foreground)) return;
        NoiroIdentitySession.Ticket ticket = NoiroIdentity.snapshot();
        if (!checking && ticket.owner.present()) {
            checking = true;
            new Thread(() -> {
                try { NoiroIdentity.refresh(ticket); }
                catch (Exception unavailable) { /* Refresh distinguishes revocation from a temporary outage. */ }
                finally { main.post(() -> checking = false); }
            }, "noiro-native-session-check").start();
        }
        main.removeCallbacks(check);
        main.postDelayed(check, 60_000L);
    }

    @Override public void onActivityResumed(Activity activity) {
        foreground = activity;
        main.removeCallbacks(check);
        tick();
    }

    @Override public void onActivityPaused(Activity activity) {
        if (foreground == activity) { foreground = null; main.removeCallbacks(check); }
    }
    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {
        if (foreground == a) { foreground = null; main.removeCallbacks(check); }
    }
}
