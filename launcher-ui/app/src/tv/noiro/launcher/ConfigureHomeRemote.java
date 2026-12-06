package tv.noiro.launcher;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.WebView;

/** Maps remote key presses to pointer input on the visible website. */
final class ConfigureHomeRemote {
    private final WebView web;
    private final View cursor;
    private final float density;
    private final Runnable holdOk = this::pickUp;
    private boolean enabled;
    private boolean dragging;
    private boolean liftedAfterPickUp;
    private int pressedKey = KeyEvent.KEYCODE_UNKNOWN;
    private long downTime;
    private float x = Float.NaN, y = Float.NaN;

    ConfigureHomeRemote(WebView web, ViewGroup overlayHost) {
        this.web = web;
        density = web.getResources().getDisplayMetrics().density;
        cursor = new View(web.getContext()) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(Canvas canvas) {
                float cx = Float.isNaN(x) ? getWidth() / 2f : x;
                float cy = Float.isNaN(y) ? getHeight() / 2f : y;
                paint.setColor(Color.BLACK);
                canvas.drawCircle(cx, cy, 10 * density, paint);
                paint.setColor(dragging ? 0xFF5DE0FF : Color.WHITE);
                canvas.drawCircle(cx, cy, 8 * density, paint);
                paint.setColor(Color.BLACK);
                canvas.drawCircle(cx, cy, 5 * density, paint);
                paint.setColor(dragging ? 0xFF5DE0FF : Color.WHITE);
                canvas.drawCircle(cx, cy, 1.5f * density, paint);
            }
        };
        cursor.setFocusable(false);
        cursor.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        cursor.setVisibility(View.GONE);
        overlayHost.addView(cursor, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    boolean isEnabled() { return enabled; }

    void setEnabled(boolean enabled) {
        cancelGesture();
        this.enabled = enabled;
        cursor.setVisibility(enabled ? View.VISIBLE : View.GONE);
    }

    boolean dispatch(KeyEvent event) {
        if (!enabled || !web.hasFocus() || !web.isShown() || web.getWidth() == 0 || web.getHeight() == 0) {
            if (dragging || pressedKey != KeyEvent.KEYCODE_UNKNOWN) cancelGesture();
            return false;
        }
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (key == KeyEvent.KEYCODE_BACK && (dragging || pressedKey != KeyEvent.KEYCODE_UNKNOWN)) {
            if (!down) cancelGesture();
            return true;
        }
        if (keyboardVisible()) {
            if (dragging || pressedKey != KeyEvent.KEYCODE_UNKNOWN) cancelGesture();
            return false;
        }
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (down) {
                if (event.getRepeatCount() == 0) startPress(key);
            } else if (pressedKey == key && event.getAction() == KeyEvent.ACTION_UP) {
                if (event.isCanceled()) cancelGesture();
                else endPress();
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT
                || key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (down) move(key, event.getRepeatCount());
            return true;
        }
        boolean previous = key == KeyEvent.KEYCODE_PAGE_UP || key == KeyEvent.KEYCODE_CHANNEL_UP;
        boolean next = key == KeyEvent.KEYCODE_PAGE_DOWN || key == KeyEvent.KEYCODE_CHANNEL_DOWN;
        if (!previous && !next) return false;
        if (down && !dragging) scroll(previous ? -3 : 3);
        return true;
    }

    void cancelGesture() {
        web.removeCallbacks(holdOk);
        pressedKey = KeyEvent.KEYCODE_UNKNOWN;
        if (dragging) sendTouch(MotionEvent.ACTION_CANCEL);
        dragging = false;
        liftedAfterPickUp = false;
        cursor.invalidate();
    }

    private void startPress(int key) {
        if (pressedKey != KeyEvent.KEYCODE_UNKNOWN) return;
        pressedKey = key;
        if (!dragging) web.postDelayed(holdOk, ViewConfiguration.getLongPressTimeout());
    }

    private void endPress() {
        web.removeCallbacks(holdOk);
        pressedKey = KeyEvent.KEYCODE_UNKNOWN;
        if (dragging) {
            if (liftedAfterPickUp) {
                sendTouch(MotionEvent.ACTION_UP);
                dragging = false;
            }
            liftedAfterPickUp = true;
        } else {
            downTime = SystemClock.uptimeMillis();
            sendTouch(MotionEvent.ACTION_DOWN);
            sendTouch(MotionEvent.ACTION_UP);
        }
        cursor.invalidate();
    }

    private void pickUp() {
        if (!enabled || !web.hasFocus() || pressedKey == KeyEvent.KEYCODE_UNKNOWN || keyboardVisible()) return;
        downTime = SystemClock.uptimeMillis();
        dragging = true;
        liftedAfterPickUp = false;
        sendTouch(MotionEvent.ACTION_DOWN);
        cursor.invalidate();
    }

    private boolean keyboardVisible() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsets insets = web.getRootWindowInsets();
            return insets != null && insets.isVisible(WindowInsets.Type.ime());
        }
        Rect frame = new Rect();
        web.getWindowVisibleDisplayFrame(frame);
        int height = Math.max(web.getRootView().getHeight(), web.getResources().getDisplayMetrics().heightPixels);
        return height - frame.height() > 120 * density;
    }

    private void move(int key, int repeats) {
        position();
        float step = Math.min(36, 12 + 3 * repeats) * density;
        if (key == KeyEvent.KEYCODE_DPAD_LEFT) x -= step;
        if (key == KeyEvent.KEYCODE_DPAD_RIGHT) x += step;
        if (key == KeyEvent.KEYCODE_DPAD_UP) y -= step;
        if (key == KeyEvent.KEYCODE_DPAD_DOWN) y += step;
        if (!dragging && (y < 0 || y >= web.getHeight())) scroll(y < 0 ? -1 : 1);
        position();
        if (dragging) sendTouch(MotionEvent.ACTION_MOVE);
        cursor.invalidate();
    }

    private void position() {
        float margin = 11 * density;
        if (Float.isNaN(x)) x = web.getWidth() / 2f;
        if (Float.isNaN(y)) y = web.getHeight() / 2f;
        x = Math.max(0, Math.min(Math.max(margin, x), web.getWidth() - margin));
        y = Math.max(0, Math.min(Math.max(margin, y), web.getHeight() - margin));
    }

    private static MotionEvent.PointerProperties pointer(boolean mouse) {
        MotionEvent.PointerProperties pointer = new MotionEvent.PointerProperties();
        pointer.id = 0;
        pointer.toolType = mouse ? MotionEvent.TOOL_TYPE_MOUSE : MotionEvent.TOOL_TYPE_FINGER;
        return pointer;
    }

    private MotionEvent.PointerCoords coordinates(float pressure) {
        MotionEvent.PointerCoords coordinates = new MotionEvent.PointerCoords();
        coordinates.x = x;
        coordinates.y = y;
        coordinates.pressure = pressure;
        coordinates.size = 1;
        return coordinates;
    }

    private void scroll(int amount) {
        position();
        MotionEvent.PointerCoords coordinates = coordinates(0);
        coordinates.setAxisValue(MotionEvent.AXIS_VSCROLL, -amount);
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1,
                new MotionEvent.PointerProperties[]{pointer(true)}, new MotionEvent.PointerCoords[]{coordinates},
                0, 0, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            if (!web.dispatchGenericMotionEvent(event)) web.scrollBy(0, Math.round(amount * 70 * density));
        } finally { event.recycle(); }
    }

    private void sendTouch(int action) {
        position();
        boolean pressed = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE;
        MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1,
                new MotionEvent.PointerProperties[]{pointer(false)},
                new MotionEvent.PointerCoords[]{coordinates(pressed ? 1 : 0)},
                0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { web.dispatchTouchEvent(event); }
        finally { event.recycle(); }
    }
}
