package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.os.Bundle;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Keeps trailer resolution visible and cancellable until the player can open. */
final class TrailerLoading implements Application.ActivityLifecycleCallbacks {
    private final Activity activity;
    private final Runnable onCancel;
    private AlertDialog dialog;
    private Thread worker;

    TrailerLoading(Activity activity, Runnable onCancel) {
        this.activity = activity;
        this.onCancel = onCancel;
        dialog = new AlertDialog.Builder(activity, R.style.Noiro_MenuDialog)
                .setMessage(Ui.tr("Carregando trailer…", "Loading trailer…", "Cargando tráiler…"))
                .setNegativeButton(android.R.string.cancel, (view, which) -> cancel())
                .setOnCancelListener(view -> cancel())
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        activity.getApplication().registerActivityLifecycleCallbacks(this);
    }

    static void resolve(Activity activity, BooleanSupplier current, Callable<TrailerResolver.Result> load,
                        Consumer<TrailerResolver.Result> play, Runnable onFailure) {
        if (!current.getAsBoolean()) return;
        TrailerLoading loading = new TrailerLoading(activity, null);
        loading.worker = new Thread(() -> {
            Runnable deliver;
            try {
                TrailerResolver.Result result = load.call();
                deliver = () -> play.accept(result);
            } catch (Exception unavailable) {
                deliver = onFailure;
            }
            Runnable resolved = deliver;
            activity.runOnUiThread(() -> {
                if (loading.dialog == null) return;
                loading.dismiss();
                if (current.getAsBoolean()) resolved.run();
            });
        }, "noiro-trailer");
        loading.worker.start();
    }

    void dismiss() {
        if (dialog == null) return;
        AlertDialog previous = dialog;
        dialog = null;
        activity.getApplication().unregisterActivityLifecycleCallbacks(this);
        previous.dismiss();
    }

    private void cancel() {
        if (dialog == null) return;
        dismiss();
        if (worker != null) worker.interrupt();
        if (onCancel != null) onCancel.run();
    }

    @Override public void onActivityPaused(Activity current) { if (current == activity) cancel(); }
    @Override public void onActivityDestroyed(Activity current) { if (current == activity) cancel(); }
    @Override public void onActivityCreated(Activity current, Bundle state) { }
    @Override public void onActivityStarted(Activity current) { }
    @Override public void onActivityResumed(Activity current) { }
    @Override public void onActivityStopped(Activity current) { }
    @Override public void onActivitySaveInstanceState(Activity current, Bundle state) { }
}
