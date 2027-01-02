package luvztroy.muse.phonebrowser;

import java.util.HashMap;
import java.util.Map;

/**
 * Pure user-agent and client-hints decisions for the phone browser
 * (bundle 1.4.24). No Android types, so the unit tests run on any
 * JVM.
 *
 * Why this exists. The stock app (dex-verified 21.0.0.28.138,
 * LX/6Xb.A00) rewrites every local-browser WebView user agent to a
 * frozen mobile Chrome string ("(Linux; Android 10; K)") and pins
 * the client hints to MOBILE=true. A stale Chromium version plus a
 * platform that does not match the phone is a bot signal by itself,
 * and the WebView-only markers ("Version/4.0", " wv") say "this is
 * an embedded WebView" on top of it.
 *
 * What this builds is not an invented browser: it is the browser the
 * phone actually runs. The Android release and the device model come
 * from the device itself, the Chromium major version comes from the
 * live client-hints metadata (the real WebView version) or, when the
 * metadata does not carry it, from the installed WebView provider
 * package. The WebView-only markers are removed because a WebView
 * claiming to be Chrome on Android should not advertise that it is
 * neither.
 *
 * Chrome sends the reduced version in the user agent
 * ("Chrome/120.0.0.0") and the full version in the client hints
 * (Sec-CH-UA-Full-Version-List), so the user agent uses the reduced
 * form and the metadata keeps the full version it already had.
 */
public final class PhoneBrowserIdentityLogic {

    /** WebView-only UA marker: the stock UA carries this. */
    public static final String WEBVIEW_VERSION_TOKEN = "Version/4.0";
    /** WebView-only UA marker: the "wv" token. */
    public static final String WEBVIEW_WV_TOKEN = " wv";

    /** Client-hints keys, same names the stock boundary uses. */
    public static final String KEY_MOBILE = "MOBILE";
    public static final String KEY_PLATFORM = "PLATFORM";
    public static final String KEY_PLATFORM_VERSION = "PLATFORM_VERSION";
    public static final String KEY_ARCHITECTURE = "ARCHITECTURE";
    public static final String KEY_BITNESS = "BITNESS";
    public static final String KEY_MODEL = "MODEL";
    public static final String KEY_WOW64 = "WOW64";
    public static final String KEY_FORM_FACTORS = "FORM_FACTORS";
    public static final String KEY_FULL_VERSION = "FULL_VERSION";
    public static final String KEY_BRAND_VERSION = "BRAND_VERSION";

    private PhoneBrowserIdentityLogic() {
    }

    /** True when the UA still carries a WebView-only marker. */
    public static boolean hasWebViewMarker(String ua) {
        if (ua == null) {
            return false;
        }
        return ua.contains(WEBVIEW_VERSION_TOKEN)
                || ua.contains(WEBVIEW_WV_TOKEN)
                || ua.contains("; wv");
    }

    /**
     * Remove every WebView-only marker and tidy the leftover
     * double spaces. A UA that only lost the marker but kept the
     * spacing is still a malformed UA.
     */
    public static String stripWebViewMarkers(String ua) {
        if (ua == null || ua.isEmpty()) {
            return ua;
        }
        String out = ua.replace(WEBVIEW_VERSION_TOKEN, "");
        out = out.replace("; wv", "");
        out = out.replace(WEBVIEW_WV_TOKEN, "");
        while (out.contains("  ")) {
            out = out.replace("  ", " ");
        }
        return out.trim();
    }

    /** Chrome major from a UA ("Chrome/120.0.6099.43"). 0 if absent. */
    public static int chromeMajorFromUserAgent(String ua) {
        if (ua == null) {
            return 0;
        }
        int at = ua.indexOf("Chrome/");
        if (at < 0) {
            return 0;
        }
        at += "Chrome/".length();
        int end = at;
        while (end < ua.length() && Character.isDigit(ua.charAt(end))) {
            end++;
        }
        if (end == at) {
            return 0;
        }
        try {
            return Integer.parseInt(ua.substring(at, end));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Chrome major from a full version ("120.0.6099.43"). 0 if absent. */
    public static int chromeMajorFromFullVersion(String fullVersion) {
        if (fullVersion == null) {
            return 0;
        }
        String head = fullVersion.trim();
        int dot = head.indexOf('.');
        if (dot >= 0) {
            head = head.substring(0, dot);
        }
        if (head.isEmpty()) {
            return 0;
        }
        try {
            int major = Integer.parseInt(head);
            return major > 0 ? major : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Full Chromium version from the client-hints metadata map. */
    public static String fullVersionFromMetadata(Map<String, Object> map) {
        if (map == null) {
            return null;
        }
        Object full = map.get(KEY_FULL_VERSION);
        if (full != null) {
            String value = String.valueOf(full).trim();
            if (!value.isEmpty()) {
                return value;
            }
        }
        // Brand-list form: "Chromium";v="120.0.6099.43", ...
        Object list = map.get("FULL_VERSION_LIST");
        if (list != null) {
            String value = String.valueOf(list);
            int at = value.indexOf("v=\"");
            if (at >= 0) {
                int from = at + 3;
                int to = value.indexOf('"', from);
                if (to > from) {
                    return value.substring(from, to);
                }
            }
        }
        return null;
    }

    /** Chromium major from the client-hints metadata map. 0 if absent. */
    public static int brandMajorFromMetadata(Map<String, Object> map) {
        if (map == null) {
            return 0;
        }
        Object brand = map.get(KEY_BRAND_VERSION);
        if (brand == null) {
            return 0;
        }
        return chromeMajorFromFullVersion(String.valueOf(brand));
    }

    /**
     * Keep the leading version part of an Android release string
     * ("13", "14.0.1", "13 (UP1A.231005.007)" -> "13"). Everything
     * after the first non-version character is a build tag and is
     * not part of the platform version.
     */
    public static String sanitizeAndroidVersion(String release) {
        if (release == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        String value = release.trim();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!Character.isDigit(c) && c != '.') {
                break;
            }
            sb.append(c);
        }
        String out = sb.toString();
        while (out.endsWith(".")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    /**
     * Platform version in the client-hints form Chrome sends
     * ("13" -> "13.0.0"). Empty when the release is unknown.
     */
    public static String platformVersion(String release) {
        String clean = sanitizeAndroidVersion(release);
        if (clean.isEmpty()) {
            return "";
        }
        String[] parts = clean.split("\\.");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append(i < parts.length && !parts[i].isEmpty()
                    ? parts[i] : "0");
        }
        return sb.toString();
    }

    /** Tidy a device model for the UA ("Build/xxx" is not a model). */
    public static String sanitizeModel(String model) {
        if (model == null) {
            return "";
        }
        String out = model.trim();
        out = out.replace("Build/", "");
        out = out.replace(";", ",");
        out = out.replace("(", "").replace(")", "");
        return out.trim();
    }

    /**
     * The Chrome-on-Android user agent this phone really is.
     * Returns null when a required fact is unknown: a UA is never
     * built from an invented version or an invented platform.
     */
    public static String buildMobileUserAgent(String androidRelease,
                                              String model,
                                              int chromeMajor) {
        String version = sanitizeAndroidVersion(androidRelease);
        if (version.isEmpty() || chromeMajor <= 0) {
            return null;
        }
        String cleanModel = sanitizeModel(model);
        String platform = cleanModel.isEmpty()
                ? "(Linux; Android " + version + ")"
                : "(Linux; Android " + version + "; " + cleanModel + ")";
        return "Mozilla/5.0 " + platform
                + " AppleWebKit/537.36 (KHTML, like Gecko) "
                + "Chrome/" + chromeMajor + ".0.0.0"
                + " Mobile Safari/537.36";
    }

    /** The Chrome-on-Windows user agent for the desktop mode. */
    public static String buildDesktopUserAgent(int chromeMajor) {
        if (chromeMajor <= 0) {
            return null;
        }
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) "
                + "Chrome/" + chromeMajor + ".0.0.0 Safari/537.36";
    }

    /**
     * Client hints that agree with the mobile Chrome user agent.
     * The captured map is copied first so the live WebView keeps its
     * real full version and brand list; only the facts this patch
     * knows to be true are replaced.
     */
    public static Map<String, Object> mobileMetadata(
            Map<String, Object> captured,
            String androidRelease,
            String model,
            String architecture,
            String bitness) {
        Map<String, Object> map = new HashMap<String, Object>();
        if (captured != null) {
            map.putAll(captured);
        }
        map.put(KEY_MOBILE, Boolean.TRUE);
        map.put(KEY_PLATFORM, "Android");
        String platformVersion = platformVersion(androidRelease);
        if (!platformVersion.isEmpty()) {
            map.put(KEY_PLATFORM_VERSION, platformVersion);
        }
        if (architecture != null && !architecture.isEmpty()) {
            map.put(KEY_ARCHITECTURE, architecture);
        }
        if (bitness != null && !bitness.isEmpty()) {
            map.put(KEY_BITNESS, bitness);
        }
        map.put(KEY_MODEL, sanitizeModel(model));
        map.put(KEY_WOW64, Boolean.FALSE);
        map.put(KEY_FORM_FACTORS, new String[] {"Mobile"});
        return map;
    }

    /** Client hints that agree with the desktop Chrome user agent. */
    public static Map<String, Object> desktopMetadata(
            Map<String, Object> captured,
            String fullVersion) {
        Map<String, Object> map = new HashMap<String, Object>();
        if (captured != null) {
            map.putAll(captured);
        }
        map.put(KEY_MOBILE, Boolean.FALSE);
        map.put(KEY_PLATFORM, "Windows");
        map.put(KEY_PLATFORM_VERSION, "15.0.0");
        map.put(KEY_ARCHITECTURE, "x86");
        map.put(KEY_BITNESS, "64");
        map.put(KEY_MODEL, "");
        map.put(KEY_WOW64, Boolean.FALSE);
        map.put(KEY_FORM_FACTORS, new String[] {"Desktop"});
        if (fullVersion != null && !fullVersion.isEmpty()
                && !map.containsKey(KEY_FULL_VERSION)) {
            map.put(KEY_FULL_VERSION, fullVersion);
        }
        return map;
    }
}
