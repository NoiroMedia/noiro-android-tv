package tv.noiro.launcher;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

final class YouTubeTrailer {
    private static final String YOUTUBE_TV = "com.google.android.youtube.tv";

    private YouTubeTrailer() {}

    static void open(Activity activity, String key) {
        if (key == null || !key.matches("[A-Za-z0-9_-]{11}")) {
            Toast.makeText(activity, "No YouTube trailer is available for this title.", Toast.LENGTH_LONG).show();
            return;
        }
        Intent watch = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=" + key));
        if (!launch(activity, new Intent(watch).setPackage(YOUTUBE_TV)) && !launch(activity, watch)) {
            Toast.makeText(activity, "No app on this TV can open the YouTube trailer.", Toast.LENGTH_LONG).show();
        }
    }

    private static boolean launch(Activity activity, Intent intent) {
        try {
            activity.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }
}
