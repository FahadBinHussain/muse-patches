package luvztroy.muse.phonebrowser;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;

/**
 * Ordinary session persistence for the phone browser (bundle
 * 1.4.22). Dex-verified stock state (21.0.0.28.138): LX/6Xb.A00
 * creates the WebView with JavaScript and DOM storage off and
 * third-party cookies on (const v6=1); LX/4NM.<init> then enables
 * JavaScript and DOM storage (const 1) and LocalBrowserTarget.A0R
 * re-enables them for the active target. So those three are not
 * gaps and are only verified/repaired here, never assumed.
 *
 * Real gaps this fills, all ordinary browser behaviour:
 * 1. No CookieManager.flush() anywhere on the local-browser path,
 *    so cookies (login/session) can be lost if the process dies
 *    before Chromium writes them. Flush on page finish.
 * 2. No settle handling: after a page finishes, wait SETTLE_MS
 *    and log loudly that the page settled, so the user interacts
 *    with a stable page.
 * 3. Visibility: while the browser is shown in the foreground,
 *    keep the WebView VISIBLE (a hidden WebView pauses rendering
 *    and timers). Checked on the existing 1s watcher tick.
 * 4. Bundle 1.4.24: a Cloudflare challenge used to sit there
 *    forever, because nothing ever let it settle and nothing ever
 *    loaded the target URL again. The challenge flow lives in
 *    PhoneBrowserChallenge and is started from here.
 *
 * The identity rules (bundle 1.4.24) live in PhoneBrowserIdentity:
 * the browser reports the Chromium version, Android release and
 * device model it actually runs, and the challenge is clicked as a
 * real pointer event at the widget's own position, never as a
 * JavaScript-dispatched fake click.
 *
 * Engine load (1.4.16), diag (1.4.17), desktop mode (1.4.20) and
 * foreground recovery (1.4.21) are untouched.
 */
public final class PhoneBrowserSession {
    private static final String TAG = "MusePhoneBrowser";
    private static final Handler HANDLER =
            new Handler(Looper.getMainLooper());

    private PhoneBrowserSession() {
    }

    /** Called from AuraApplication.onCreate via desktop settings. */
    public static void init(Context context) {
        try {
            CookieManager cookies = CookieManager.getInstance();
            cookies.setAcceptCookie(true);
            flushCookies(cookies);
            Log.i(TAG, "phone browser session persistence installed"
                    + " acceptCookie=" + cookies.acceptCookie());
            PhoneBrowserDiag.record(
                    "phone browser session persistence installed");
        } catch (Throwable t) {
            Log.e(TAG, "phone browser session init FAILED", t);
            PhoneBrowserDiag.record(
                    "phone browser session init FAILED " + t);
        }
    }

    /** Creation hook, alongside the desktop mode apply hook. */
    public static void onCreate(WebView webView) {
        try {
            CookieManager cookies = CookieManager.getInstance();
            cookies.setAcceptCookie(true);
            acceptThirdPartyCookies(cookies, webView);
            WebSettings settings = webView.getSettings();
            boolean js = settings.getJavaScriptEnabled();
            boolean dom = settings.getDomStorageEnabled();
            // Stock LX/4NM enables both at target creation; repair
            // only an actual gap and say so loudly.
            if (PhoneBrowserSessionLogic.needsRepair(js)) {
                settings.setJavaScriptEnabled(true);
                Log.e(TAG, "phone browser session repaired"
                        + " javaScriptEnabled false->true");
            }
            if (PhoneBrowserSessionLogic.needsRepair(dom)) {
                settings.setDomStorageEnabled(true);
                Log.e(TAG, "phone browser session repaired"
                        + " domStorageEnabled false->true");
            }
            flushCookies(cookies);
            Log.i(TAG, "phone browser session create"
                    + " javaScript=" + settings.getJavaScriptEnabled()
                    + " domStorage=" + settings.getDomStorageEnabled()
                    + " acceptCookie=" + cookies.acceptCookie()
                    + " thirdPartyCookies=true cookiesFlushed=true");
            PhoneBrowserDiag.record("phone browser session create");
        } catch (Throwable t) {
            Log.e(TAG, "phone browser session create FAILED", t);
            PhoneBrowserDiag.record(
                    "phone browser session create FAILED " + t);
        }
    }

    /**
     * Page-finished hook on the WebViewClient (LX/4Yq): flush
     * cookies so the session survives process death, then start
     * the settle wait. Returns nothing; stock handling proceeds.
     */
    public static void onPageFinished(final WebView webView,
                                      final String url) {
        try {
            if (!PhoneBrowserSessionLogic.shouldFlushCookies(url)) {
                return;
            }
            flushCookies(CookieManager.getInstance());
            final long startedMs = System.currentTimeMillis();
            Log.i(TAG, "phone browser session page finished,"
                    + " cookies flushed, settle wait "
                    + PhoneBrowserSessionLogic.SETTLE_MS + "ms url=" + url);
            PhoneBrowserDiag.record(
                    "phone browser session page finished cookies flushed");
            // Bundle 1.4.24: a Cloudflare challenge needs the settle
            // time, a real click at the widget and a re-navigation of
            // the target URL. The flow owns its own timing.
            PhoneBrowserChallenge.onPageFinished(webView, url);
            HANDLER.postDelayed(new Runnable() {
                @Override public void run() {
                    long elapsed =
                            System.currentTimeMillis() - startedMs;
                    String current = webView.getUrl();
                    if (PhoneBrowserSessionLogic.isSettled(
                            url, current, elapsed)) {
                        flushCookies(CookieManager.getInstance());
                        Log.i(TAG, "phone browser session page settled"
                                + " elapsedMs=" + elapsed
                                + " cookies flushed url=" + url);
                        PhoneBrowserDiag.record(
                                "phone browser session page settled");
                    } else {
                        Log.i(TAG, "phone browser session settle"
                                + " superseded elapsedMs=" + elapsed
                                + " finishedUrl=" + url
                                + " currentUrl=" + current);
                    }
                }
            }, PhoneBrowserSessionLogic.SETTLE_MS);
        } catch (Throwable t) {
            Log.e(TAG, "phone browser session page-finished FAILED", t);
            PhoneBrowserDiag.record(
                    "phone browser session page-finished FAILED " + t);
        }
    }

    /** Existing 1s watcher tick from the desktop button sync. */
    public static void onVisibilityTick(WebView webView) {
        try {
            boolean shown = webView.isShown();
            boolean windowVisible =
                    webView.getWindowVisibility() == View.VISIBLE;
            if (PhoneBrowserSessionLogic.shouldRestoreVisibility(
                    shown, windowVisible, webView.getVisibility(),
                    View.VISIBLE)) {
                webView.setVisibility(View.VISIBLE);
                Log.e(TAG, "phone browser session visibility restored"
                        + " shown=true windowVisible=true");
                PhoneBrowserDiag.record(
                        "phone browser session visibility restored");
            }
        } catch (Throwable t) {
            Log.e(TAG, "phone browser session visibility FAILED", t);
        }
    }

    // CookieManager.flush() and setAcceptThirdPartyCookies() are
    // API 21; the compile stub jar is older, so call them by
    // reflection and log loudly if the runtime lacks them.
    private static void flushCookies(CookieManager cookies) {
        try {
            cookies.getClass().getMethod("flush").invoke(cookies);
        } catch (Throwable t) {
            Log.e(TAG, "phone browser session cookie flush FAILED", t);
            PhoneBrowserDiag.record(
                    "phone browser session cookie flush FAILED " + t);
        }
    }

    private static void acceptThirdPartyCookies(CookieManager cookies,
                                                WebView webView) {
        try {
            cookies.getClass().getMethod("setAcceptThirdPartyCookies",
                    WebView.class, boolean.class)
                    .invoke(cookies, webView, Boolean.TRUE);
        } catch (Throwable t) {
            Log.e(TAG, "phone browser session third-party cookies"
                    + " FAILED", t);
            PhoneBrowserDiag.record("phone browser session"
                    + " third-party cookies FAILED " + t);
        }
    }
}
