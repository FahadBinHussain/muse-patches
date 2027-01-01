package luvztroy.muse.phonebrowser;

import android.util.Log;
import android.webkit.WebSettings;
import android.webkit.WebView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Desktop mode for the phone (local) browser, bundle 1.4.18.
 *
 * Stock flow (dex-verified, Muse 21.0.0.28.138): LX/6Xb.A00 creates
 * every LocalBrowserWebView and rewrites the default WebView user
 * agent to a frozen mobile Chrome UA: platform "(Linux; Android 10;
 * K)", "Version/4.0" removed, Chrome major frozen, and the "Mobile"
 * token kept. It also sets UA client-hints metadata with
 * MOBILE=true. Sites that block mobile browsers (Messenger web is
 * the reported case) therefore refuse the phone browser even though
 * the engine itself works (1.4.16/1.4.17).
 *
 * This helper runs at the end of LX/6Xb.A00, after all stock setup,
 * and converts that same WebView to a desktop identity: Windows
 * desktop platform in the UA string, "Mobile" token removed, and
 * client-hints metadata MOBILE=false / PLATFORM=Windows / empty
 * MODEL. The automation viewport is widened separately in the patch
 * (LX/2lW 384x832 -> 1280x800 CSS px) so desktop layouts actually
 * fit. Nothing in the engine load / registration / dispatch path is
 * touched, so the 1.4.16 load fix and 1.4.17 diag fix stay intact.
 *
 * Every step logs loudly under MusePhoneBrowser. A metadata failure
 * is logged with the exact exception and does not undo the UA string
 * change; the log line says which parts applied.
 */
public final class PhoneBrowserDesktopMode {
    private static final String TAG = "MusePhoneBrowser";

    private PhoneBrowserDesktopMode() {
    }

    public static void apply(WebView webView) {
        try {
            WebSettings settings = webView.getSettings();
            String before = settings.getUserAgentString();
            String after = toDesktopUserAgent(before);
            settings.setUserAgentString(after);
            settings.setUseWideViewPort(true);
            settings.setLoadWithOverviewMode(true);
            boolean metadata = applyDesktopMetadata(settings);
            Log.e(TAG, "desktop mode applied metadata=" + metadata
                    + " ua=" + after);
            PhoneBrowserDiag.record("desktop mode applied metadata="
                    + metadata);
        } catch (Throwable t) {
            Log.e(TAG, "desktop mode FAILED", t);
            PhoneBrowserDiag.record("desktop mode FAILED " + t);
        }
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
     * Rewrite UA client-hints metadata through the same boundary
     * interface stock code uses (LX/6Xi.A00 wraps WebSettings, field
     * A00 is the WebSettingsBoundaryInterface). Reflection only, so
     * no obfuscated type is referenced at compile time. Returns
     * false loudly if the shape changed; never guesses.
     */
    private static boolean applyDesktopMetadata(WebSettings settings) {
        try {
            Class<?> converter = Class.forName("X.6Xi");
            Method wrap = converter.getDeclaredMethod("A00",
                    WebSettings.class);
            wrap.setAccessible(true);
            Object wrapped = wrap.invoke(null, settings);
            Field boundaryField = wrapped.getClass().getField("A00");
            Object boundary = boundaryField.get(wrapped);
            if (boundary == null) {
                Log.e(TAG, "desktop mode metadata unavailable: "
                        + "boundary is null (unsupported WebView)");
                return false;
            }
            Method getMap = boundary.getClass().getMethod(
                    "getUserAgentMetadataMap");
            @SuppressWarnings("unchecked")
            Map<String, Object> current =
                    (Map<String, Object>) getMap.invoke(boundary);
            Map<String, Object> map = new HashMap<String, Object>();
            if (current != null) {
                map.putAll(current);
            }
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
