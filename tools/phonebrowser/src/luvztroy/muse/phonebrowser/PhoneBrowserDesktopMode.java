package luvztroy.muse.phonebrowser;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import android.webkit.WebSettings;
import android.webkit.WebView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Desktop mode toggle for the phone (local) browser, bundle 1.4.19.
 *
 * Stock flow (dex-verified, Muse 21.0.0.28.138): LX/6Xb.A00 creates
 * every LocalBrowserWebView and rewrites the default WebView user
 * agent to a frozen mobile Chrome UA ("(Linux; Android 10; K)",
 * "Mobile" token kept, client-hints MOBILE=true). LX/2lW
 * <init>(densityDpi) fixes the automation viewport at 384x832 CSS px
 * (A00 = density/160 scale, A01 = densityDpi, A02 = packed
 * width<<32|height device px, LX/2MG.A0K). LocalBrowserTarget.A0a
 * (String) is the navigation entry: it normalizes the URL, runs it
 * through LX/4N9.A01, then loadUrl on the target WebView (field
 * A0Y; rendering field A0X, its LX/2lW field A0D).
 *
 * Toggle, two sides, neither forced:
 * 1. User: Settings row "Phone browser desktop mode"
 *    (PhoneBrowserDesktopSettings) writes SharedPreferences
 *    muse_phone_browser/desktop_mode, default ON (the 1.4.18
 *    behaviour until the user changes it).
 * 2. Agent: per-target override by navigating the phone browser to
 *    https://muse-desktop-mode.invalid/on?next=<urlencoded target>
 *    (or /off, or /auto to clear). onNavigate intercepts that marker
 *    at Target.A0a entry, sets the override for that WebView only,
 *    applies it, and returns the next URL so the real navigation
 *    proceeds in the same call. The override never writes the user
 *    preference.
 *
 * Effect timing, exact: the user-agent string and client-hints
 * metadata are (re)applied before every navigation load in
 * onNavigate, so a toggle change takes effect from the next page
 * navigation, not on the already-loaded page. The LX/2lW packed
 * viewport is set at creation from the user preference and updated
 * on toggle for rendering/coordinate mapping; a mid-session layout
 * resize of an already-created target is not guaranteed, a new
 * browser task always gets the current mode's viewport.
 *
 * Nothing in the engine load / registration / dispatch path is
 * touched, so the 1.4.16 load fix and 1.4.17 diag fix stay intact.
 * Every change logs loudly under MusePhoneBrowser.
 */
public final class PhoneBrowserDesktopMode {
    private static final String TAG = "MusePhoneBrowser";
    static final String PREFS = "muse_phone_browser";
    static final String KEY_DESKTOP = "desktop_mode";
    static final boolean DEFAULT_DESKTOP = true;
    static final String MARKER_HOST = "muse-desktop-mode.invalid";

    private static volatile Context appContext;

    private static final class State {
        String mobileUa;
        Map<String, Object> mobileMetadata;
        Boolean override; // agent per-target override, null = follow user
        Boolean applied;  // last mode actually applied to this WebView
    }

    private static final Map<WebView, State> STATES =
            new WeakHashMap<WebView, State>();

    private PhoneBrowserDesktopMode() {
    }

    public static void setAppContext(Context context) {
        if (context != null) {
            appContext = context.getApplicationContext();
        }
    }

    private static SharedPreferences prefs(Context context) {
        Context ctx = context != null ? context.getApplicationContext()
                : appContext;
        return ctx == null ? null
                : ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean userDesktopEnabled(Context context) {
        SharedPreferences prefs = prefs(context);
        if (prefs == null) {
            Log.e(TAG, "desktop mode pref unavailable (no context), "
                    + "using default=" + DEFAULT_DESKTOP);
            return DEFAULT_DESKTOP;
        }
        return prefs.getBoolean(KEY_DESKTOP, DEFAULT_DESKTOP);
    }

    public static void setUserDesktopEnabled(Context context,
                                             boolean enabled) {
        SharedPreferences prefs = prefs(context);
        if (prefs == null) {
            Log.e(TAG, "desktop mode pref write FAILED: no context");
            return;
        }
        prefs.edit().putBoolean(KEY_DESKTOP, enabled).apply();
        Log.e(TAG, "desktop mode user toggle=" + enabled
                + " (applies from next navigation)");
        PhoneBrowserDiag.record("desktop mode user toggle=" + enabled);
    }

    private static State stateFor(WebView webView) {
        synchronized (STATES) {
            State state = STATES.get(webView);
            if (state == null) {
                state = new State();
                STATES.put(webView, state);
            }
            return state;
        }
    }

    /** Creation hook, end of LX/6Xb.A00 after all stock setup. */
    public static void apply(WebView webView) {
        try {
            setAppContext(webView.getContext());
            State state = stateFor(webView);
            WebSettings settings = webView.getSettings();
            if (state.mobileUa == null) {
                state.mobileUa = settings.getUserAgentString();
                state.mobileMetadata = getMetadataMap(settings);
            }
            boolean desktop = userDesktopEnabled(webView.getContext());
            applyMode(webView, state, desktop, "create/user-pref");
        } catch (Throwable t) {
            Log.e(TAG, "desktop mode create FAILED", t);
            PhoneBrowserDiag.record("desktop mode create FAILED " + t);
        }
    }

    /**
     * Navigation hook, entry of LocalBrowserTarget.A0a(String).
     * Returns the URL the stock code should navigate to: the marker
     * URL is replaced by its next= target, anything else is returned
     * unchanged after (re)applying the effective mode.
     */
    public static String onNavigate(Object target, String url) {
        try {
            WebView webView = webViewOf(target);
            if (webView == null) {
                Log.e(TAG, "desktop mode navigate: no WebView on target, "
                        + "url unchanged");
                return url;
            }
            setAppContext(webView.getContext());
            State state = stateFor(webView);
            if (state.mobileUa == null) {
                state.mobileUa = webView.getSettings().getUserAgentString();
                state.mobileMetadata =
                        getMetadataMap(webView.getSettings());
            }
            String next = consumeMarker(state, url);
            boolean desktop = state.override != null
                    ? state.override.booleanValue()
                    : userDesktopEnabled(webView.getContext());
            if (state.applied == null
                    || state.applied.booleanValue() != desktop) {
                applyMode(webView, state, desktop,
                        state.override != null ? "agent-override"
                                : "user-pref");
                updateViewport(target, desktop);
            }
            return next != null ? next : url;
        } catch (Throwable t) {
            Log.e(TAG, "desktop mode navigate FAILED, url unchanged", t);
            PhoneBrowserDiag.record("desktop mode navigate FAILED " + t);
            return url;
        }
    }

    /**
     * If url is the agent marker, set/clear the override and return
     * the next URL (about:blank when absent). Otherwise null.
     */
    static String consumeMarker(State state, String url) {
        if (url == null) return null;
        Uri uri;
        try {
            uri = Uri.parse(url.trim());
        } catch (Throwable t) {
            return null;
        }
        if (!MARKER_HOST.equalsIgnoreCase(uri.getHost())) return null;
        String path = uri.getPath() == null ? "" : uri.getPath();
        if ("/on".equals(path)) {
            state.override = Boolean.TRUE;
        } else if ("/off".equals(path)) {
            state.override = Boolean.FALSE;
        } else if ("/auto".equals(path)) {
            state.override = null;
        } else {
            Log.e(TAG, "desktop mode marker unknown path=" + path
                    + ", override unchanged");
            return "about:blank";
        }
        Log.e(TAG, "desktop mode agent override=" + state.override);
        PhoneBrowserDiag.record(
                "desktop mode agent override=" + state.override);
        String next = uri.getQueryParameter("next");
        return next == null || next.isEmpty() ? "about:blank" : next;
    }

    /** LX/2lW.<init> hook, before return: size from user preference. */
    public static void adjustViewport(Object viewport) {
        try {
            boolean desktop = userDesktopEnabled(null);
            setViewport(viewport, desktop);
            Log.e(TAG, "desktop mode viewport create desktop=" + desktop);
        } catch (Throwable t) {
            Log.e(TAG, "desktop mode viewport FAILED", t);
            PhoneBrowserDiag.record("desktop mode viewport FAILED " + t);
        }
    }

    private static void updateViewport(Object target, boolean desktop) {
        try {
            Object rendering = field(target, "A0X");
            Object viewport = rendering == null ? null
                    : field(rendering, "A0D");
            if (viewport == null) {
                Log.e(TAG, "desktop mode viewport update unavailable: "
                        + "rendering/viewport field missing");
                return;
            }
            setViewport(viewport, desktop);
        } catch (Throwable t) {
            Log.e(TAG, "desktop mode viewport update FAILED", t);
        }
    }

    private static void setViewport(Object viewport, boolean desktop)
            throws Exception {
        Field scaleField = viewport.getClass().getField("A00");
        double scale = scaleField.getDouble(viewport);
        int width = (int) Math.round((desktop ? 1280.0 : 384.0) * scale);
        int height = (int) Math.round((desktop ? 800.0 : 832.0) * scale);
        long packed = ((long) width << 32) | (height & 0xffffffffL);
        viewport.getClass().getField("A02").setLong(viewport, packed);
    }

    private static WebView webViewOf(Object target) {
        Object value = field(target, "A0Y");
        return value instanceof WebView ? (WebView) value : null;
    }

    private static Object field(Object owner, String name) {
        if (owner == null) return null;
        try {
            Field f = owner.getClass().getField(name);
            f.setAccessible(true);
            return f.get(owner);
        } catch (Throwable t) {
            Log.e(TAG, "desktop mode field " + name + " FAILED " + t);
            return null;
        }
    }

    private static void applyMode(WebView webView, State state,
                                  boolean desktop, String reason) {
        WebSettings settings = webView.getSettings();
        if (desktop) {
            settings.setUserAgentString(
                    toDesktopUserAgent(state.mobileUa));
            settings.setUseWideViewPort(true);
            settings.setLoadWithOverviewMode(true);
            Map<String, Object> map = state.mobileMetadata == null
                    ? new HashMap<String, Object>()
                    : new HashMap<String, Object>(state.mobileMetadata);
            map.put("MOBILE", Boolean.FALSE);
            map.put("PLATFORM", "Windows");
            map.put("PLATFORM_VERSION", "15.0.0");
            map.put("ARCHITECTURE", "x86");
            map.put("BITNESS", "64");
            map.put("MODEL", "");
            map.put("WOW64", Boolean.FALSE);
            List<String> formFactors = new ArrayList<String>();
            formFactors.add("Desktop");
            map.put("FORM_FACTORS", formFactors.toArray(new String[0]));
            boolean metadata = setMetadataMap(settings, map);
            Log.e(TAG, "desktop mode ON reason=" + reason
                    + " metadata=" + metadata
                    + " ua=" + settings.getUserAgentString());
            PhoneBrowserDiag.record("desktop mode ON reason=" + reason
                    + " metadata=" + metadata);
        } else {
            settings.setUserAgentString(state.mobileUa);
            settings.setUseWideViewPort(false);
            settings.setLoadWithOverviewMode(false);
            boolean metadata = state.mobileMetadata != null
                    && setMetadataMap(settings, state.mobileMetadata);
            Log.e(TAG, "desktop mode OFF reason=" + reason
                    + " metadataRestored=" + metadata
                    + " ua=" + settings.getUserAgentString());
            PhoneBrowserDiag.record("desktop mode OFF reason=" + reason
                    + " metadataRestored=" + metadata);
        }
        state.applied = Boolean.valueOf(desktop);
    }

    static String toDesktopUserAgent(String ua) {
        if (ua == null || ua.isEmpty()) {
            return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Safari/537.36";
        }
        String out = ua.replaceAll("\\(Linux; Android[^)]*\\)",
                "(Windows NT 10.0; Win64; x64)");
        out = out.replace(" Mobile Safari/", " Safari/");
        out = out.replace(" Mobile/", " ");
        return out;
    }

    /**
     * UA client-hints metadata through the same boundary interface
     * stock code uses (LX/6Xi.A00 wraps WebSettings, field A00 is
     * the WebSettingsBoundaryInterface). Reflection only, so no
     * obfuscated type is referenced at compile time. Failures are
     * logged loudly and reported, never guessed around.
     */
    private static Object boundary(WebSettings settings) throws Exception {
        Class<?> converter = Class.forName("X.6Xi");
        Method wrap = converter.getDeclaredMethod("A00",
                WebSettings.class);
        wrap.setAccessible(true);
        Object wrapped = wrap.invoke(null, settings);
        Field boundaryField = wrapped.getClass().getField("A00");
        return boundaryField.get(wrapped);
    }

    private static Map<String, Object> getMetadataMap(
            WebSettings settings) {
        try {
            Object boundary = boundary(settings);
            if (boundary == null) {
                Log.e(TAG, "desktop mode metadata unavailable: "
                        + "boundary is null (unsupported WebView)");
                return null;
            }
            Method getMap = boundary.getClass().getMethod(
                    "getUserAgentMetadataMap");
            @SuppressWarnings("unchecked")
            Map<String, Object> current =
                    (Map<String, Object>) getMap.invoke(boundary);
            return current == null ? null
                    : new HashMap<String, Object>(current);
        } catch (Throwable t) {
            Log.e(TAG, "desktop mode metadata read FAILED", t);
            return null;
        }
    }

    private static boolean setMetadataMap(WebSettings settings,
                                          Map<String, Object> map) {
        try {
            Object boundary = boundary(settings);
            if (boundary == null) {
                Log.e(TAG, "desktop mode metadata unavailable: "
                        + "boundary is null (unsupported WebView)");
                return false;
            }
            Method setMap = boundary.getClass().getMethod(
                    "setUserAgentMetadataFromMap", Map.class);
            setMap.invoke(boundary, map);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "desktop mode metadata FAILED", t);
            return false;
        }
    }
}
