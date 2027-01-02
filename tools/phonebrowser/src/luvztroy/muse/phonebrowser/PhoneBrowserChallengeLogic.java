package luvztroy.muse.phonebrowser;

import java.util.Locale;

/**
 * Pure decisions for the Cloudflare challenge flow (bundle 1.4.24).
 * No Android types, so the unit tests run on any JVM.
 *
 * The flow follows the proven method
 * (knowledge/TECH-INTERSTITIAL-RENAVIGATE): a challenge usually
 * solves itself at the JS level while the visible page stays stale,
 * so the page is left alone for the settle time and then the target
 * URL is loaded again. The solved state lives in the cookies
 * (cf_clearance) and persists for the rest of the session.
 *
 * The click is a real pointer event at the widget's own position,
 * never a JavaScript-dispatched fake click (the method's rule: the
 * real checkbox is clicked, not a synthesised DOM event).
 */
public final class PhoneBrowserChallengeLogic {

    /** Settle wait after the challenge page loaded, milliseconds. */
    public static final long SETTLE_MS = 12000L;
    /** Wait after a real touch was dispatched, milliseconds. */
    public static final long TOUCH_WAIT_MS = 8000L;
    /** Wait after the target URL was loaded again, milliseconds. */
    public static final long NAV_WAIT_MS = 12000L;
    /** Wait after the widget was scrolled into view, milliseconds. */
    public static final long SCROLL_WAIT_MS = 1500L;

    /** Re-navigations before the challenge counts as a refusal. */
    public static final int MAX_RENAVIGATIONS = 3;
    /** Real touches before the flow stops trying to click. */
    public static final int MAX_TOUCH_ATTEMPTS = 2;

    /** The cookie Cloudflare sets once a challenge is solved. */
    public static final String CLEARANCE_COOKIE = "cf_clearance";

    /** Click point inside the widget frame, CSS px (method 2b). */
    public static final float CHECKBOX_OFFSET_X = 21f;
    public static final float CHECKBOX_OFFSET_Y = 32f;

    public static final String ACTION_STOP_SOLVED = "stop-solved";
    public static final String ACTION_STOP_FAILED = "stop-failed";
    public static final String ACTION_TOUCH = "touch";
    public static final String ACTION_RENAVIGATE = "renavigate";

    private PhoneBrowserChallengeLogic() {
    }

    /** True when the URL is a Cloudflare challenge endpoint. */
    public static boolean looksLikeChallengeUrl(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(Locale.US);
        return lower.contains("/cdn-cgi/challenge-platform")
                || lower.contains("/cdn-cgi/l/chk")
                || lower.contains("__cf_chl");
    }

    /** True when the page title is a Cloudflare interstitial title. */
    public static boolean looksLikeChallengeTitle(String title) {
        if (title == null) {
            return false;
        }
        String lower = title.toLowerCase(Locale.US);
        return lower.contains("just a moment")
                || lower.contains("attention required")
                || lower.contains("checking your browser")
                || lower.contains("one more step")
                || lower.contains("ddos protection by");
    }

    /** The host of a URL, "" when it cannot be read. */
    public static String hostOf(String url) {
        if (url == null) {
            return "";
        }
        String rest = url;
        int scheme = rest.indexOf("://");
        if (scheme >= 0) {
            rest = rest.substring(scheme + 3);
        }
        int cut = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                cut = i;
                break;
            }
        }
        String host = rest.substring(0, cut);
        int at = host.lastIndexOf('@');
        if (at >= 0) {
            host = host.substring(at + 1);
        }
        int colon = host.indexOf(':');
        if (colon > 0) {
            host = host.substring(0, colon);
        }
        return host.toLowerCase(Locale.US);
    }

    /**
     * True when the cookie header carries cf_clearance. The value
     * itself is never returned or logged, only its length.
     */
    public static boolean hasClearanceCookie(String cookieHeader) {
        return clearanceCookieLength(cookieHeader) > 0;
    }

    /** Length of the cf_clearance value, 0 when it is absent. */
    public static int clearanceCookieLength(String cookieHeader) {
        if (cookieHeader == null || cookieHeader.isEmpty()) {
            return 0;
        }
        String[] parts = cookieHeader.split(";");
        String prefix = CLEARANCE_COOKIE + "=";
        for (String part : parts) {
            String value = part.trim();
            if (value.startsWith(prefix)) {
                return value.length() - prefix.length();
            }
        }
        return 0;
    }

    /**
     * The next step of the flow.
     *
     * @param clearance      cf_clearance is present: solved.
     * @param widget         a challenge widget is on the page.
     * @param touchDone      a real touch was already dispatched.
     * @param touchAttempts  how many touches were attempted.
     * @param renavigations  how many times the target URL was loaded again.
     */
    public static String nextAction(boolean clearance,
                                    boolean widget,
                                    boolean touchDone,
                                    int touchAttempts,
                                    int renavigations) {
        if (clearance) {
            return ACTION_STOP_SOLVED;
        }
        if (widget && !touchDone && touchAttempts < MAX_TOUCH_ATTEMPTS) {
            return ACTION_TOUCH;
        }
        if (renavigations < MAX_RENAVIGATIONS) {
            return ACTION_RENAVIGATE;
        }
        return ACTION_STOP_FAILED;
    }

    /**
     * CSS pixels to WebView pixels. The page's own viewport width
     * (window.innerWidth) and the WebView layout width give the
     * scale, so the mapping survives the app's own viewport pinning.
     */
    public static float cssToDevice(float css, float cssViewport,
                                    int viewSize) {
        if (cssViewport <= 0f || viewSize <= 0) {
            return 0f;
        }
        return css * (viewSize / cssViewport);
    }

    /** True when a CSS point lies inside the page viewport. */
    public static boolean isPointVisible(float x, float y,
                                         float viewportWidth,
                                         float viewportHeight) {
        return x >= 0f && y >= 0f
                && x <= viewportWidth && y <= viewportHeight;
    }

    /** The click point inside the widget frame (method 2b offset). */
    public static float clickX(float frameLeft) {
        return frameLeft + CHECKBOX_OFFSET_X;
    }

    public static float clickY(float frameTop) {
        return frameTop + CHECKBOX_OFFSET_Y;
    }
}
