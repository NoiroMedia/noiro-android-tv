package tv.noiro.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/** Renders the bundled Home editor with an origin-bound channel to the native account client. */
public final class ConfigureHomeActivity extends Activity {
    static final String ORIGIN = "https://noiro-home.invalid";
    static final String EDITOR = ORIGIN + "/index.html";
    private static final String ASSET_ROOT = "configure-home";
    private static final String CONTENT_POLICY = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
            + "img-src 'self' https: data: blob:; font-src 'self' data: https:; connect-src 'self' blob:; "
            + "frame-src 'none'; object-src 'none'; form-action 'none'; base-uri 'none'";
    private static final Map<String, String> ASSET_HEADERS = assetHeaders();
    private static final int IMPORT = 841, EXPORT = 842;
    private static final int EXPORT_LIMIT = 2 * 1024 * 1024;
    private static final int REQUEST_LIMIT = 2 * EXPORT_LIMIT + 4 * 1024;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor requests = new ThreadPoolExecutor(3, 3, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(24), runnable -> new Thread(runnable, "noiro-studio-editor"));
    private AccountState owner;
    private float scale;
    private boolean pageFailed;
    private volatile int navigation;
    private FrameLayout body;
    private TextView status, reload, pointer, done;
    private WebView web;
    private WebMessagePort channel;
    private ConfigureHomeRemote remote;
    private ValueCallback<Uri[]> selectedFile;
    private int importNavigation;
    private byte[] pendingFile;
    private int exportNavigation;

    static void open(Activity from) {
        if (AppIdentity.standalone(from)) from.startActivity(new Intent(from, ConfigureHomeActivity.class));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (KidsMode.blockAdultScreen(this)) return;
        owner = NoiroAccount.current();
        if (!AppIdentity.standalone(this)) { finish(); return; }
        Ui.init(this);
        scale = TvUi.k(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TvUi.BG);
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(px(38), px(9), px(38), px(6));
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));
        TextView title = TvUi.text(this, scale, 39, Ui.displaySemibold, TvUi.INK);
        title.setText(text(R.string.configure_home_title));
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        pointer = action(toolbar, R.string.configure_home_pointer, () -> setPointer(remote != null && !remote.isEnabled()));
        reload = action(toolbar, R.string.configure_home_reload, () -> reload());
        done = action(toolbar, R.string.configure_home_done, this::leave);
        TextView help = TvUi.text(this, scale, 25, Ui.regular, TvUi.DIM);
        help.setText(text(R.string.configure_home_help));
        help.setPadding(px(38), px(4), px(38), px(12));
        root.addView(help, new LinearLayout.LayoutParams(-1, -2));
        body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        status = TvUi.text(this, scale, 29, Ui.medium, TvUi.INK);
        status.setGravity(Gravity.CENTER);
        status.setPadding(px(75), px(40), px(75), px(40));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText(text(R.string.login_connecting_noiro));
        body.addView(status, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        if (!owner.signedIn()) {
            showSignedOut(toolbar, help);
            return;
        }
        pointer.requestFocus();
        if (startWeb()) {
            for (View button : new View[]{pointer, reload, done}) button.setNextFocusDownId(web.getId());
            web.setNextFocusUpId(pointer.getId());
        }
    }

    private void showSignedOut(LinearLayout toolbar, TextView help) {
        pointer.setVisibility(View.GONE);
        reload.setVisibility(View.GONE);
        help.setVisibility(View.GONE);
        status.setText(text(R.string.configure_home_sign_in_required));
        action(toolbar, R.string.configure_home_sign_in, () -> {
            startActivity(new Intent(this, OnboardingActivity.class).putExtra("manage", true));
            finish();
        }).requestFocus();
    }

    private TextView action(LinearLayout row, int label, Runnable click) {
        TextView button = TvUi.button(this, scale, text(label), view -> click.run());
        button.setId(View.generateViewId());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.leftMargin = px(16);
        row.addView(button, params);
        return button;
    }

    private String text(int id) { return Ui.string(this, id); }
    private int px(int size) { return Math.round(size * scale); }

    private boolean startWeb() {
        try {
            WebView browser = new WebView(this);
            web = browser;
            browser.setId(View.generateViewId());
            browser.setFocusable(true);
            browser.setFocusableInTouchMode(true);
            browser.setBackgroundColor(TvUi.BG);
            browser.setOverScrollMode(View.OVER_SCROLL_NEVER);
            WebSettings settings = browser.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setAllowFileAccessFromFileURLs(false);
            settings.setAllowUniversalAccessFromFileURLs(false);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            settings.setSafeBrowsingEnabled(true);
            settings.setSupportMultipleWindows(false);
            settings.setJavaScriptCanOpenWindowsAutomatically(false);
            settings.setUseWideViewPort(true);
            settings.setLoadWithOverviewMode(true);
            browser.setWebViewClient(new NoiroWebClient());
            browser.setWebChromeClient(new NoiroChromeClient());
            browser.setDownloadListener((url, userAgent, disposition, mimeType, length) -> notice(R.string.configure_home_export_failed));
            body.addView(browser, 0, new FrameLayout.LayoutParams(-1, -1));
            remote = new ConfigureHomeRemote(browser, body);
            CookieManager.getInstance().setAcceptThirdPartyCookies(browser, false);
            openForOwner(browser);
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            showUnavailable();
            return false;
        }
    }

    private void openForOwner(WebView browser) {
        android.content.SharedPreferences preferences = getSharedPreferences("configure-home-web", MODE_PRIVATE);
        String key = PlayerSegmentStore.key(owner, "configure-home-editor");
        if (!key.equals(preferences.getString("owner", ""))) {
            // The packaged WebView's own local drafts cannot be shared between TV accounts.
            browser.clearCache(true);
            WebStorage.getInstance().deleteAllData();
            preferences.edit().putString("owner", key).apply();
        }
        browser.loadUrl(EDITOR);
    }

    @Override protected void onResume() {
        super.onResume();
        if (owner != null && !ownsScreen()) {
            notice(R.string.configure_home_update_required);
            finish();
            return;
        }
        if (web != null) web.onResume();
    }

    @Override protected void onPause() {
        if (remote != null) remote.cancelGesture();
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        requests.shutdownNow();
        closeWeb();
        super.onDestroy();
    }

    private boolean ownsScreen() {
        return !isFinishing() && !isDestroyed() && sameOwner();
    }

    private boolean sameOwner() {
        if (owner == null) return false;
        AccountState current = NoiroAccount.current();
        return owner.signedIn() ? current.owns(owner.authKey, owner.uid) : !current.signedIn();
    }

    private void closeWeb() {
        navigation++;
        closeChannel();
        cancelImport();
        pendingFile = null;
        if (remote != null) { remote.setEnabled(false); remote.cancelGesture(); remote = null; }
        WebView browser = web;
        web = null;
        if (browser != null) {
            body.removeAllViews();
            body.addView(status, new FrameLayout.LayoutParams(-1, -1));
            browser.destroy();
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (remote != null && remote.isEnabled() && web.hasFocus() && event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
            if (event.getAction() == KeyEvent.ACTION_UP) setPointer(false);
            return true;
        }
        if (remote != null && remote.dispatch(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        if (remote != null && remote.isEnabled() && web.hasFocus()) setPointer(false);
        else leave();
    }

    private void setPointer(boolean enabled) {
        if (remote == null || !ownsScreen()) return;
        remote.setEnabled(enabled);
        pointer.setText(text(enabled ? R.string.configure_home_pointer_on : R.string.configure_home_pointer));
        if (enabled) {
            web.requestFocus();
            notice(R.string.configure_home_pointer_help);
        } else pointer.requestFocus();
    }

    private void reload() {
        if (web == null || !ownsScreen()) return;
        if (pageFailed) web.loadUrl(EDITOR);
        else confirm(R.string.configure_home_reload, R.string.configure_home_reload, () -> {
            if (web != null) web.loadUrl(EDITOR);
        });
    }

    private void leave() {
        if (web == null || pageFailed || !trusted(web.getUrl())) finish();
        else confirm(R.string.configure_home_exit_title, R.string.configure_home_leave, this::finish);
    }

    private void confirm(int title, int positive, Runnable action) {
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog).setTitle(text(title))
                .setMessage(text(R.string.configure_home_exit_message))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(text(positive), (dialog, button) -> action.run()).show();
    }

    private void notice(int label) { Toast.makeText(this, text(label), Toast.LENGTH_LONG).show(); }

    private void showQr(String url) {
        if (!ownsScreen()) return;
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(px(30), px(10), px(30), px(14));
        ImageView qr = new ImageView(this);
        try { qr.setImageBitmap(TvUi.qrBitmap(Qr.encode(url), px(300))); }
        catch (IllegalArgumentException tooLong) { return; }
        qr.setContentDescription(text(R.string.configure_home_qr_code));
        panel.addView(qr, new LinearLayout.LayoutParams(px(300), px(300)));
        new AlertDialog.Builder(this, R.style.Noiro_MenuDialog)
                .setTitle(text(R.string.configure_home_open_external))
                .setView(panel).setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(android.R.string.copy, (box, option) -> copy(url)).show();
    }

    private void showUnavailable() {
        closeWeb();
        status.setText(text(R.string.configure_home_webview_unavailable));
        status.setVisibility(View.VISIBLE);
        pointer.setEnabled(false);
        reload.setEnabled(false);
        done.requestFocus();
    }

    static boolean trusted(String url) {
        URI uri = httpsUri(url);
        return uri != null && "noiro-home.invalid".equalsIgnoreCase(uri.getHost());
    }

    private static boolean editorDocument(String url) {
        if (!trusted(url)) return false;
        String path = httpsUri(url).getRawPath();
        return "/index.html".equals(path) || "/".equals(path);
    }

    private static URI httpsUri(String url) {
        if (url == null || url.length() > 8192) return null;
        try {
            URI uri = new URI(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443) ? uri : null;
        } catch (java.net.URISyntaxException invalid) { return null; }
    }

    private static String assetPath(String url) {
        if (!trusted(url)) return "";
        String path = httpsUri(url).getRawPath();
        if ("/".equals(path)) path = "/index.html";
        if (path == null || !path.matches("(/[a-zA-Z0-9][a-zA-Z0-9_.-]*)+")) return "";
        return ASSET_ROOT + path;
    }

    private final class NoiroWebClient extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView browser, WebResourceRequest request) {
            String url = request.getUrl().toString();
            if (request.isForMainFrame() && editorDocument(url)) return false;
            if (request.isForMainFrame() && request.hasGesture() && !trusted(url) && url.length() <= 700
                    && httpsUri(url) != null) main.post(() -> showQr(url));
            return true;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView browser, WebResourceRequest request) {
            String url = request.getUrl().toString();
            if (!trusted(url)) return !request.isForMainFrame() && httpsUri(url) != null ? null : denied();
            if (!"GET".equals(request.getMethod()) || request.isForMainFrame() && !editorDocument(url)) return denied();
            String file = assetPath(url);
            if (file.isEmpty()) return denied();
            String type = mimeType(file);
            if (type == null) return denied();
            try {
                String encoding = type.startsWith("text/") || "application/json".equals(type) ? "UTF-8" : null;
                return new WebResourceResponse(type, encoding, 200, "OK", ASSET_HEADERS, getAssets().open(file));
            } catch (IOException unavailable) {
                return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", Collections.emptyMap(),
                        new ByteArrayInputStream(new byte[0]));
            }
        }

        @Override public void onPageStarted(WebView browser, String url, android.graphics.Bitmap favicon) {
            navigation++;
            closeChannel();
            if (remote != null) remote.cancelGesture();
            cancelImport();
            pendingFile = null;
            pageFailed = !editorDocument(url);
            if (pageFailed) { browser.stopLoading(); loadFailed(); }
        }

        @Override public void onPageCommitVisible(WebView browser, String url) {
            if (editorDocument(url) && !pageFailed) status.setVisibility(View.GONE);
        }

        @Override public void onPageFinished(WebView browser, String url) {
            if (browser == web && editorDocument(url) && !pageFailed && ownsScreen()) openChannel(browser);
        }

        @Override public void onReceivedError(WebView browser, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) loadFailed();
        }

        @Override public void onReceivedHttpError(WebView browser, WebResourceRequest request, WebResourceResponse error) {
            if (request.isForMainFrame()) loadFailed();
        }

        @Override public boolean onRenderProcessGone(WebView browser, RenderProcessGoneDetail detail) {
            if (browser == web) showUnavailable();
            return true;
        }

        private void loadFailed() {
            pageFailed = true;
            if (remote != null && remote.isEnabled()) setPointer(false);
            status.setBackgroundColor(TvUi.BG);
            status.setText(text(R.string.configure_home_load_failed));
            status.setVisibility(View.VISIBLE);
            reload.requestFocus();
        }
    }

    private static WebResourceResponse denied() {
        return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", Collections.emptyMap(),
                new ByteArrayInputStream(new byte[0]));
    }

    private static Map<String, String> assetHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Security-Policy", CONTENT_POLICY);
        headers.put("Referrer-Policy", "no-referrer");
        headers.put("X-Content-Type-Options", "nosniff");
        return Collections.unmodifiableMap(headers);
    }

    private static String mimeType(String file) {
        String extension = file.substring(file.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        switch (extension) {
            case "html": return "text/html";
            case "css": return "text/css";
            case "js": case "mjs": return "text/javascript";
            case "json": case "map": return "application/json";
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "webp": return "image/webp";
            case "gif": return "image/gif";
            case "avif": return "image/avif";
            case "ico": return "image/x-icon";
            case "svg": return "image/svg+xml";
            case "woff": return "font/woff";
            case "woff2": return "font/woff2";
            case "ttf": return "font/ttf";
            default: return null;
        }
    }

    private final class NoiroChromeClient extends WebChromeClient {
        @Override public boolean onJsAlert(WebView browser, String url, String message, JsResult result) { return blockDialog(url, result); }
        @Override public boolean onJsConfirm(WebView browser, String url, String message, JsResult result) { return blockDialog(url, result); }
        @Override public boolean onJsPrompt(WebView browser, String url, String message, String value, JsPromptResult result) {
            return blockDialog(url, result);
        }
        @Override public boolean onJsBeforeUnload(WebView browser, String url, String message, JsResult result) {
            return blockDialog(url, result);
        }

        private boolean blockDialog(String url, JsResult result) {
            if (ownsScreen() && trusted(url)) return false;
            result.cancel();
            return true;
        }

        @Override public boolean onShowFileChooser(WebView browser, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (!activeBrowser() || browser != web || params.getMode() != FileChooserParams.MODE_OPEN || params.isCaptureEnabled()) {
                callback.onReceiveValue(null);
                return true;
            }
            cancelImport();
            selectedFile = callback;
            importNavigation = navigation;
            boolean image = false;
            for (String type : params.getAcceptTypes()) image |= type != null && type.startsWith("image/");
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(image ? "image/*" : "application/json");
            try { startActivityForResult(pick, IMPORT); }
            catch (RuntimeException unavailable) { cancelImport(); notice(R.string.configure_home_import_failed); }
            return true;
        }
    }

    private boolean activeBrowser() { return ownsScreen() && web != null && !pageFailed && editorDocument(web.getUrl()); }

    private void cancelImport() {
        ValueCallback<Uri[]> callback = selectedFile;
        selectedFile = null;
        if (callback != null) callback.onReceiveValue(null);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        Uri selected = result == RESULT_OK && data != null ? data.getData() : null;
        if (request == IMPORT) {
            ValueCallback<Uri[]> callback = selectedFile;
            selectedFile = null;
            if (callback != null) {
                boolean readable = activeBrowser() && importNavigation == navigation && documentGrant(data, selected, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                callback.onReceiveValue(readable ? new Uri[]{selected} : null);
                if (selected != null && !readable && activeBrowser()) notice(R.string.configure_home_import_failed);
            }
        } else if (request == EXPORT) {
            byte[] bytes = pendingFile;
            pendingFile = null;
            if (bytes != null && selected != null && activeBrowser() && exportNavigation == navigation) {
                if (documentGrant(data, selected, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) writeExport(selected, bytes);
                else notice(R.string.configure_home_export_failed);
            }
        }
    }

    private boolean documentGrant(Intent data, Uri uri, int flag) {
        if (uri == null || !"content".equals(uri.getScheme()) || (data.getFlags() & flag) == 0) return false;
        try {
            return DocumentsContract.isDocumentUri(this, uri)
                    && checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(), flag)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException rejected) { return false; }
    }

    private void writeExport(Uri target, byte[] bytes) {
        android.content.ContentResolver resolver = getApplicationContext().getContentResolver();
        new Thread(() -> {
            try (OutputStream output = resolver.openOutputStream(target)) {
                if (output == null) throw new java.io.IOException("Document unavailable");
                output.write(bytes);
            } catch (Exception unavailable) {
                main.post(() -> { if (ownsScreen()) notice(R.string.configure_home_export_failed); });
            }
        }, "noiro-home-export").start();
    }

    private void openChannel(WebView browser) {
        if (channel != null || !owner.signedIn() || !activeBrowser()) return;
        try {
            WebMessagePort[] ports = browser.createWebMessageChannel();
            channel = ports[0];
            int document = navigation;
            channel.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                @Override public void onMessage(WebMessagePort port, WebMessage message) {
                    handleRequest(port, document, message.getData());
                }
            }, main);
            browser.postWebMessage(new WebMessage("noiro-studio-port", new WebMessagePort[]{ports[1]}), Uri.parse(ORIGIN));
        } catch (RuntimeException unsupported) {
            showUnavailable();
        }
    }

    private void closeChannel() {
        WebMessagePort previous = channel;
        channel = null;
        if (previous != null) try { previous.close(); } catch (RuntimeException ignored) { }
    }

    private boolean currentChannel(WebMessagePort port, int document) {
        return port == channel && document == navigation && activeBrowser();
    }

    private void handleRequest(WebMessagePort port, int document, String message) {
        if (!currentChannel(port, document) || message == null || message.length() > REQUEST_LIMIT) return;
        final JSONObject request;
        try { request = new JSONObject(message); }
        catch (JSONException invalid) { return; }
        Object id = request.opt("id");
        if (!(id instanceof Number) && (!(id instanceof String) || ((String) id).length() > 128)) return;
        String path = request.optString("path");
        String method = request.optString("method").toUpperCase(Locale.ROOT);
        JSONObject payload = request.optJSONObject("body");
        if (!path.startsWith("/api/account/") || path.length() > 2_048 || !method.matches("GET|POST|PUT|PATCH|DELETE")
                || request.has("body") && !request.isNull("body") && payload == null) {
            send(port, document, id, 400, error("invalid_editor_request"));
            return;
        }
        if ("POST".equals(method) && "/api/account/native-download".equals(path)) {
            boolean started = payload != null && pickExport(payload.optString("name"), payload.optString("text"));
            send(port, document, id, started ? 202 : 400, started ? new JSONObject() : error("native_export_failed"));
            return;
        }
        if ("POST".equals(method) && "/api/account/native-copy".equals(path)) {
            boolean copied = payload != null && copy(payload.optString("text"));
            send(port, document, id, copied ? 200 : 400, copied ? new JSONObject() : error("native_clipboard_failed"));
            return;
        }
        try {
            requests.execute(() -> {
                if (!sameOwner() || document != navigation) return;
                StudioEditorClient.Result response = StudioEditorClient.request(getApplicationContext(), owner, path, method, payload);
                main.post(() -> {
                    if (sameOwner() && response.status >= 200 && response.status < 300 && !"GET".equals(method))
                        StudioHome.editorReturned();
                    send(port, document, id, response.status, response.body);
                });
            });
        } catch (RejectedExecutionException busy) {
            send(port, document, id, 429, error("editor_busy"));
        }
    }

    private void send(WebMessagePort port, int document, Object id, int status, Object response) {
        if (!currentChannel(port, document)) return;
        try {
            JSONObject result = new JSONObject().put("id", id).put("status", status)
                    .put("body", response == null ? JSONObject.NULL : response);
            port.postMessage(new WebMessage(result.toString()));
        } catch (JSONException | RuntimeException ignored) { }
    }

    private static JSONObject error(String name) {
        try { return new JSONObject().put("error", name); }
        catch (JSONException impossible) { throw new AssertionError(impossible); }
    }

    private boolean copy(String value) {
        if (value.isEmpty() || value.length() > 240_000 || !ownsScreen()) return false;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) return false;
        try {
            ClipData clip = ClipData.newPlainText(text(R.string.configure_home_title), value);
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
            clipboard.setPrimaryClip(clip);
            return true;
        } catch (RuntimeException unavailable) { return false; }
    }

    private boolean pickExport(String filename, String value) {
        if (pendingFile != null || !activeBrowser() || value.isEmpty() || value.length() > EXPORT_LIMIT) return false;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > EXPORT_LIMIT) return false;
        String name = filename.matches("[a-zA-Z0-9][a-zA-Z0-9_. -]{0,119}\\.json") ? filename : "noiro-home.json";
        pendingFile = bytes;
        exportNavigation = navigation;
        Intent output = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(output, EXPORT);
            return true;
        } catch (RuntimeException unavailable) {
            pendingFile = null;
            notice(R.string.configure_home_export_failed);
            return false;
        }
    }
}
