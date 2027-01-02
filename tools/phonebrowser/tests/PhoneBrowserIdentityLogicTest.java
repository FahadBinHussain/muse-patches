package luvztroy.muse.phonebrowser;

import java.util.HashMap;
import java.util.Map;

/**
 * Unit tests for PhoneBrowserIdentityLogic (bundle 1.4.24).
 * Plain JVM, no framework: run via tools/phonebrowser/run_tests.sh,
 * which build.sh runs before every bundle build. Fails loud.
 */
public final class PhoneBrowserIdentityLogicTest {
    private static int passed;
    private static int failed;

    private static void check(String name, boolean actual,
                              boolean expected) {
        if (actual == expected) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name + " expected=" + expected
                    + " actual=" + actual);
        }
    }

    private static void checkText(String name, String actual,
                                  String expected) {
        if (expected == null ? actual == null
                : expected.equals(actual)) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name + " expected=" + expected
                    + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        String webviewUa = "Mozilla/5.0 (Linux; Android 10; K) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 "
                + "Chrome/74.0.3729.157 Mobile Safari/537.36 wv";
        String chromeUa = "Mozilla/5.0 (Linux; Android 13; Pixel 7) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) "
                + "Chrome/120.0.0.0 Mobile Safari/537.36";

        // WebView markers.
        check("webview ua has a marker",
                PhoneBrowserIdentityLogic.hasWebViewMarker(webviewUa),
                true);
        check("chrome ua has no marker",
                PhoneBrowserIdentityLogic.hasWebViewMarker(chromeUa),
                false);
        check("null ua has no marker",
                PhoneBrowserIdentityLogic.hasWebViewMarker(null), false);
        String stripped =
                PhoneBrowserIdentityLogic.stripWebViewMarkers(webviewUa);
        check("strip removes the version marker",
                stripped.contains("Version/4.0"), false);
        check("strip removes the wv marker",
                stripped.contains(" wv"), false);
        check("strip keeps the rest",
                stripped.contains("Chrome/74.0.3729.157"), true);
        check("strip leaves no double space",
                stripped.contains("  "), false);
        checkText("strip of a clean ua is unchanged",
                PhoneBrowserIdentityLogic.stripWebViewMarkers(chromeUa),
                chromeUa);

        // Chromium version.
        check("chrome major from ua",
                PhoneBrowserIdentityLogic.chromeMajorFromUserAgent(
                        "Mozilla/5.0 Chrome/120.0.6099.43 Safari/537.36")
                        == 120, true);
        check("chrome major from a frozen ua",
                PhoneBrowserIdentityLogic.chromeMajorFromUserAgent(webviewUa)
                        == 74, true);
        check("chrome major without chrome",
                PhoneBrowserIdentityLogic.chromeMajorFromUserAgent(
                        "Mozilla/5.0 Safari/537.36") == 0, true);
        check("chrome major from a null ua",
                PhoneBrowserIdentityLogic.chromeMajorFromUserAgent(null) == 0,
                true);
        check("chrome major from a full version",
                PhoneBrowserIdentityLogic.chromeMajorFromFullVersion(
                        "120.0.6099.43") == 120, true);
        check("chrome major from a bare major",
                PhoneBrowserIdentityLogic.chromeMajorFromFullVersion("120")
                        == 120, true);
        check("chrome major from garbage",
                PhoneBrowserIdentityLogic.chromeMajorFromFullVersion("beta")
                        == 0, true);

        // Client-hints metadata.
        Map<String, Object> meta = new HashMap<String, Object>();
        meta.put("FULL_VERSION", "120.0.6099.43");
        checkText("full version from the metadata",
                PhoneBrowserIdentityLogic.fullVersionFromMetadata(meta),
                "120.0.6099.43");
        Map<String, Object> list = new HashMap<String, Object>();
        list.put("FULL_VERSION_LIST",
                "\"Chromium\";v=\"120.0.6099.43\", \"Not)A;Brand\";v=\"24\"");
        checkText("full version from the brand list",
                PhoneBrowserIdentityLogic.fullVersionFromMetadata(list),
                "120.0.6099.43");
        checkText("no full version in the metadata",
                PhoneBrowserIdentityLogic.fullVersionFromMetadata(null),
                null);
        Map<String, Object> brand = new HashMap<String, Object>();
        brand.put("BRAND_VERSION", "120");
        check("brand major from the metadata",
                PhoneBrowserIdentityLogic.brandMajorFromMetadata(brand)
                        == 120, true);
        check("brand major without a brand",
                PhoneBrowserIdentityLogic.brandMajorFromMetadata(
                        new HashMap<String, Object>()) == 0, true);

        // Android release and model.
        checkText("android release",
                PhoneBrowserIdentityLogic.sanitizeAndroidVersion("13"),
                "13");
        checkText("android release with a suffix",
                PhoneBrowserIdentityLogic.sanitizeAndroidVersion(
                        "13 (UP1A.231005.007)"), "13");
        checkText("platform version from a major",
                PhoneBrowserIdentityLogic.platformVersion("13"), "13.0.0");
        checkText("platform version from a minor",
                PhoneBrowserIdentityLogic.platformVersion("12.1"),
                "12.1.0");
        checkText("platform version from nothing",
                PhoneBrowserIdentityLogic.platformVersion(""), "");
        checkText("model is kept",
                PhoneBrowserIdentityLogic.sanitizeModel("Pixel 7"),
                "Pixel 7");
        checkText("model without a build tag",
                PhoneBrowserIdentityLogic.sanitizeModel("Build/ABC123"),
                "ABC123");

        // The mobile identity.
        String mobile = PhoneBrowserIdentityLogic.buildMobileUserAgent(
                "13", "Pixel 7", 120);
        checkText("mobile user agent", mobile,
                "Mozilla/5.0 (Linux; Android 13; Pixel 7) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0.0.0 Mobile Safari/537.36");
        check("mobile user agent has no webview marker",
                PhoneBrowserIdentityLogic.hasWebViewMarker(mobile), false);
        checkText("mobile user agent without a model",
                PhoneBrowserIdentityLogic.buildMobileUserAgent(
                        "13", "", 120),
                "Mozilla/5.0 (Linux; Android 13) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0.0.0 Mobile Safari/537.36");
        check("no user agent without a version",
                PhoneBrowserIdentityLogic.buildMobileUserAgent(
                        "13", "Pixel 7", 0) == null, true);
        check("no user agent without an android release",
                PhoneBrowserIdentityLogic.buildMobileUserAgent(
                        "", "Pixel 7", 120) == null, true);
        check("no user agent without a chrome version",
                PhoneBrowserIdentityLogic.buildMobileUserAgent(
                        "13", "Pixel 7", 0) == null, true);

        // The desktop identity.
        checkText("desktop user agent",
                PhoneBrowserIdentityLogic.buildDesktopUserAgent(120),
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0.0.0 Safari/537.36");
        check("no desktop user agent without a version",
                PhoneBrowserIdentityLogic.buildDesktopUserAgent(0) == null,
                true);

        // Client hints that agree with the user agent.
        Map<String, Object> mobileMeta =
                PhoneBrowserIdentityLogic.mobileMetadata(meta, "13",
                        "Pixel 7", "arm", "64");
        check("mobile hints say mobile",
                Boolean.TRUE.equals(
                        mobileMeta.get("MOBILE")), true);
        check("mobile hints say android",
                "Android".equals(mobileMeta.get("PLATFORM")), true);
        check("mobile hints carry the real platform version",
                "13.0.0".equals(mobileMeta.get("PLATFORM_VERSION")), true);
        check("mobile hints carry the real model",
                "Pixel 7".equals(mobileMeta.get("MODEL")), true);
        check("mobile hints are not wow64",
                Boolean.FALSE.equals(mobileMeta.get("WOW64")), true);
        String[] factors = (String[]) mobileMeta.get("FORM_FACTORS");
        check("mobile hints say mobile form factor",
                factors != null && factors.length == 1
                        && "Mobile".equals(factors[0]), true);
        check("mobile hints keep the live full version",
                "120.0.6099.43".equals(mobileMeta.get("FULL_VERSION")),
                true);

        Map<String, Object> desktopMeta =
                PhoneBrowserIdentityLogic.desktopMetadata(meta, null);
        check("desktop hints are not mobile",
                Boolean.FALSE.equals(desktopMeta.get("MOBILE")), true);
        check("desktop hints say windows",
                "Windows".equals(desktopMeta.get("PLATFORM")), true);
        String[] desktopFactors =
                (String[]) desktopMeta.get("FORM_FACTORS");
        check("desktop hints say desktop form factor",
                desktopFactors != null && desktopFactors.length == 1
                        && "Desktop".equals(desktopFactors[0]), true);
        check("desktop hints keep the live full version",
                "120.0.6099.43".equals(desktopMeta.get("FULL_VERSION")),
                true);

        System.out.println("identity logic tests: " + passed
                + " passed, " + failed + " failed");
        if (failed > 0) {
            System.out.println("LOUD: identity logic tests failed");
            System.exit(1);
        }
    }
}
