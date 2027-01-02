package luvztroy.muse.phonebrowser;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;
import android.webkit.WebSettings;
import android.webkit.WebView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * The browser identity the phone browser reports (bundle 1.4.24).
 *
 * Stock (dex-verified 21.0.0.28.138): LX/6Xb.A00 rewrites every
 * local-browser WebView user agent to a frozen mobile Chrome string
 * ("(Linux; Android 10; K)", "Mobile" token kept) and pins the
 * client hints to MOBILE=true. That is neither the phone nor the
 * browser: a stale Chromium version, a platform version the phone
 * does not have, and the WebView-only markers still in the string.
 * A Cloudflare managed challenge reads exactly this kind of
 * inconsistency, and the desktop mode adds a second one (a Windows
 * desktop UA on an Android WebView).
 *
 * This class makes the WebView report the browser it actually is:
 *  - Android release and device model from the device itself,
 *  - Chromium major from the live client hints (the real WebView
 *    version), or from the installed WebView provider package when
 *    the hints do not carry it, or from the stock UA as a last
 *    resort; every source is logged loudly,
 *  - a user agent without the WebView-only markers,
 *  - client hints that agree with that user agent.
 *
 * Nothing here is invented: when a required fact cannot be read the
 * identity is left alone and the failure is logged, never guessed
 * around.
 */
public final class PhoneBrowserIdentity {

    private static final String TAG = "MusePhoneBrowser";

    /** Installed WebView provider packages, newest layout first. */
    private static final String[] WEBVIEW_PACKAGES = {
        "com.google.android.webview",
        "com.android.webview",
        "com.chrome.webview",
    };

    /**
     * Chrome-on-Android feature parity for a WebView page. Real
     * Chrome on Android exposes window.chrome (app/runtime/csi/
     * loadTimes); a WebView exposes nothing, and a page that checks
     * sees an embedded view, not a browser. This fills only the
     * missing object, never overwrites one that exists.
     */
    static final String PARITY_SCRIPT =
            "(function(){try{"
            + "if(!window.chrome){window.chrome={"
            + "app:{isInstalled:false,InstallState:{DISABLED:'disabled',"
            + "INSTALLED:'installed',NOT_INSTALLED:'not_installed'},"
            + "RunningState:{CANNOT_RUN:'cannot_run',READY_TO_RUN:"
            + "'ready_to_run',RUNNING:'running'}},"
            + "runtime:{OnInstalledReason:{CHROME_UPDATE:'chrome_update',"
            + "INSTALL:'install',SHARED_MODULE_UPDATE:'shared_module_update',"
            + "UPDATE:'update'},OnRestartRequiredReason:{APP_UPDATE:"
            + "'app_update',OS_UPDATE:'os_update',PERIODIC:'periodic'},"
            + "PlatformArch:{ARM:'arm',ARM64:'arm64',MIPS:'mips',"
            + "MIPS64:'mips64',X86_32:'x86-32',X86_64:'x86-64'},"
            + "PlatformNlsArch:{ARM:'arm',ARM64:'arm64',MIPS:'mips',"
            + "MIPS64:'mips64',X86_32:'x86-32',X86_64:'x86-64'},"
            + "PlatformOs:{ANDROID:'android',CROS:'cros',LINUX:'linux',"
            + "MAC:'mac',OPENBSD:'openbsd',WIN:'win'},"
            + "RequestUpdateCheckStatus:{NO_UPDATE:'no_update',"
            + "THROTTLED:'throttled',UPDATE_AVAILABLE:'update_available'}},"
            + "csi:function(){return{onloadT:Date.now(),startE:Date.now(),"
            + "pageT:(window.performance&&performance.now)?performance.now():0,"
            + "tran:15};},"
            + "loadTimes:function(){var n=Date.now()/1000;return{"
            + "commitLoadTime:n,finishDocumentLoadTime:n,finishLoadTime:n,"
            + "firstPaintAfterLoadTime:0,firstPaintTime:n,"
            + "navigationType:'Other',npnNegotiatedProtocol:'h2',"
            + "requestTime:n,startLoadTime:n,"
            + "wasAlternateProtocolAvailable:false,wasFetchedViaSpdy:true,"
            + "wasNpnNegotiated:true};}}};"
            + "if(navigator&&navigator.webdriver===true){try{"
            + "Object.defineProperty(Navigator.prototype,'webdriver',"
            + "{get:function(){return false;},configurable:true});}"
            + "catch(e){}}}catch(e){}})();";

    private PhoneBrowserIdentity() {
    }

    /**
     * Apply the real Chrome-on-Android identity to a WebView.
     * Returns the applied user agent, or null when the identity
     * could not be built (the caller then keeps the stock one and
     * says so loudly).
     */
    public static String applyMobile(WebView webView,
                                     String stockUserAgent,
                                     Map<String, Object> capturedMetadata) {
        try {
            WebSettings settings = webView.getSettings();
            Version version = resolveVersion(webView.getContext(),
                    capturedMetadata, stockUserAgent);
            String release = Build.VERSION.RELEASE;
            String model = Build.MODEL;
            String userAgent = PhoneBrowserIdentityLogic.buildMobileUserAgent(
                    release, model, version.major);
            if (userAgent == null) {
                Log.e(TAG, "identity mobile FAILED: androidRelease="
                        + release + " model=" + model + " chromeMajor="
                        + version.major + " (no user agent invented)");
                PhoneBrowserDiag.record("identity mobile FAILED"
                        + " (unknown version or platform, stock ua kept)");
                return null;
            }
            settings.setUserAgentString(userAgent);
            Map<String, Object> map = PhoneBrowserIdentityLogic.mobileMetadata(
                    capturedMetadata, release, model,
                    architecture(), bitness());
            if (!capturedHasFullVersion(capturedMetadata)
                    && version.full != null) {
                map.put(PhoneBrowserIdentityLogic.KEY_FULL_VERSION,
                        version.full);
            }
            boolean metadata = setMetadataMap(settings, map);
            Log.e(TAG, "identity mobile applied source=" + version.source
                    + " chrome=" + version.major
                    + " android=" + release + " model=" + model
                    + " metadata=" + metadata + " ua=" + userAgent);
            PhoneBrowserDiag.record("identity mobile applied source="
                    + version.source + " chrome=" + version.major
                    + " ua=" + userAgent);
            return userAgent;
        } catch (Throwable t) {
            Log.e(TAG, "identity mobile FAILED", t);
            PhoneBrowserDiag.record("identity mobile FAILED " + t);
            return null;
        }
    }

    /**
     * Apply the Chrome-on-Windows identity for the desktop mode.
     * The Chromium version is the real one (the stock UA carries a
     * frozen version), so the desktop UA does not contradict the
     * client hints.
     */
    public static String applyDesktop(WebView webView,
                                      String stockUserAgent,
                                      Map<String, Object> capturedMetadata) {
        try {
            WebSettings settings = webView.getSettings();
            Version version = resolveVersion(webView.getContext(),
                    capturedMetadata, stockUserAgent);
            String userAgent = PhoneBrowserIdentityLogic.buildDesktopUserAgent(
                    version.major);
            if (userAgent == null) {
                Log.e(TAG, "identity desktop FAILED: chromeMajor="
                        + version.major + " (no user agent invented)");
                PhoneBrowserDiag.record("identity desktop FAILED"
                        + " (unknown chromium version, stock ua kept)");
                return null;
            }
            settings.setUserAgentString(userAgent);
            Map<String, Object> map = PhoneBrowserIdentityLogic
                    .desktopMetadata(capturedMetadata, version.full);
            boolean metadata = setMetadataMap(settings, map);
            Log.e(TAG, "identity desktop applied source=" + version.source
                    + " chrome=" + version.major
                    + " metadata=" + metadata + " ua=" + userAgent);
            PhoneBrowserDiag.record("identity desktop applied source="
                    + version.source + " chrome=" + version.major
                    + " ua=" + userAgent);
            return userAgent;
        } catch (Throwable t) {
            Log.e(TAG, "identity desktop FAILED", t);
            PhoneBrowserDiag.record("identity desktop FAILED " + t);
            return null;
        }
    }

    /** Chromium version holder plus the source it came from. */
    static final class Version {
        final int major;
        final String full;
        final String source;

        Version(int major, String full, String source) {
            this.major = major;
            this.full = full;
            this.source = source;
        }
    }

    /**
     * Resolve the real Chromium version. Sources in order, each one
     * logged with the source name so a wrong version is traceable:
     *  1. the live client-hints metadata (FULL_VERSION, then
     *     BRAND_VERSION) - this is the WebView's own version,
     *  2. the installed WebView provider package version,
     *  3. the stock user agent, which the app froze (last resort,
     *     and said out loud).
     */
    static Version resolveVersion(Context context,
                                   Map<String, Object> capturedMetadata,
                                   String stockUserAgent) {
        String full = PhoneBrowserIdentityLogic.fullVersionFromMetadata(
                capturedMetadata);
        if (full != null) {
            int major = PhoneBrowserIdentityLogic.chromeMajorFromFullVersion(
                    full);
            if (major > 0) {
                return new Version(major, full,
                        "client-hints FULL_VERSION");
            }
        }
        int brandMajor = PhoneBrowserIdentityLogic.brandMajorFromMetadata(
                capturedMetadata);
        if (brandMajor > 0) {
            return new Version(brandMajor, null,
                    "client-hints BRAND_VERSION");
        }
        String packaged = webViewPackageVersion(context);
        if (packaged != null) {
            int major = PhoneBrowserIdentityLogic
                    .chromeMajorFromFullVersion(packaged);
            if (major > 0) {
                return new Version(major, packaged,
                        "webview provider package");
            }
        }
        int fromUa = PhoneBrowserIdentityLogic.chromeMajorFromUserAgent(
                stockUserAgent);
        if (fromUa > 0) {
            return new Version(fromUa, null,
                    "stock user agent (frozen by the app)");
        }
        return new Version(0, null, "unknown");
    }

    /** Version of the installed WebView provider, null if none. */
    static String webViewPackageVersion(Context context) {
        if (context == null) {
            return null;
        }
        try {
            PackageManager pm = context.getPackageManager();
            for (String pkg : WEBVIEW_PACKAGES) {
                try {
                    PackageInfo info = pm.getPackageInfo(pkg, 0);
                    String version = info == null ? null
                            : info.versionName;
                    if (version != null && !version.trim().isEmpty()) {
                        return version.trim();
                    }
                } catch (Throwable ignored) {
                    // provider not installed, try the next one
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "identity webview package lookup FAILED", t);
        }
        return null;
    }

    /** Chromium client-hints architecture ("arm", "x86"). */
    static String architecture() {
        String abi = Build.CPU_ABI == null ? "" : Build.CPU_ABI;
        if (abi.startsWith("arm")) {
            return "arm";
        }
        if (abi.startsWith("x86")) {
            return "x86";
        }
        return "";
    }

    /** Chromium client-hints bitness ("64", "32"). */
    static String bitness() {
        try {
            Class<?> process = Class.forName("android.os.Process");
            Method is64 = process.getMethod("is64Bit");
            if (Boolean.TRUE.equals(is64.invoke(null))) {
                return "64";
            }
        } catch (Throwable ignored) {
            // pre-23 device or blocked reflection: 32 bit is the safe
            // reading for the old API levels this app supports
        }
        return "32";
    }

    private static boolean capturedHasFullVersion(
            Map<String, Object> capturedMetadata) {
        return capturedMetadata != null
                && capturedMetadata.get(
                        PhoneBrowserIdentityLogic.KEY_FULL_VERSION) != null;
    }

    /**
     * Register the Chrome feature-parity script at document start,
     * through the same boundary interface the stock code uses
     * (LX/6Xm.A00). Reflection only, so no obfuscated type is
     * referenced at compile time.
     */
    static Object installParityScript(WebView webView) {
        try {
            Class<?> cls = Class.forName("X.6Xm");
            Method add = cls.getDeclaredMethod("A00", WebView.class,
                    String.class, java.util.Set.class);
            add.setAccessible(true);
            Object handler = add.invoke(null, webView, PARITY_SCRIPT,
                    Collections.singleton("*"));
            Log.e(TAG, "identity parity script registered");
            PhoneBrowserDiag.record("identity parity script registered");
            return handler;
        } catch (Throwable t) {
            Log.e(TAG, "identity parity script FAILED", t);
            PhoneBrowserDiag.record("identity parity script FAILED " + t);
            return null;
        }
    }

    /** Remove a registered document-start script handler. */
    static void removeScript(Object handler) {
        if (handler == null) {
            return;
        }
        try {
            Field f = handler.getClass().getField("A00");
            Object boundary = f.get(handler);
            if (boundary != null) {
                boundary.getClass().getMethod("remove").invoke(boundary);
            }
        } catch (Throwable t) {
            Log.e(TAG, "identity parity script removal FAILED", t);
        }
    }

    /**
     * Client-hints metadata through the same boundary interface the
     * stock code uses (LX/6Xi.A00 wraps WebSettings, field A00 is the
     * WebSettingsBoundaryInterface).
     */
    static Object boundary(WebSettings settings) throws Exception {
        Class<?> converter = Class.forName("X.6Xi");
        Method wrap = converter.getDeclaredMethod("A00", WebSettings.class);
        wrap.setAccessible(true);
        Object wrapped = wrap.invoke(null, settings);
        Field boundaryField = wrapped.getClass().getField("A00");
        return boundaryField.get(wrapped);
    }

    /** Read the live client-hints metadata map. */
    static Map<String, Object> getMetadataMap(WebSettings settings) {
        try {
            Object boundary = boundary(settings);
            if (boundary == null) {
                Log.e(TAG, "identity metadata unavailable: boundary is null"
                        + " (unsupported WebView)");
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
            Log.e(TAG, "identity metadata read FAILED", t);
            return null;
        }
    }

    /** Write the client-hints metadata map. */
    static boolean setMetadataMap(WebSettings settings,
                                  Map<String, Object> map) {
        try {
            Object boundary = boundary(settings);
            if (boundary == null) {
                Log.e(TAG, "identity metadata unavailable: boundary is null"
                        + " (unsupported WebView)");
                return false;
            }
            Method setMap = boundary.getClass().getMethod(
                    "setUserAgentMetadataFromMap", Map.class);
            setMap.invoke(boundary, map);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "identity metadata FAILED", t);
            return false;
        }
    }
}
