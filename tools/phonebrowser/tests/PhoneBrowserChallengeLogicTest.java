package luvztroy.muse.phonebrowser;

/**
 * Unit tests for PhoneBrowserChallengeLogic (bundle 1.4.24).
 * Plain JVM, no framework: run via tools/phonebrowser/run_tests.sh,
 * which build.sh runs before every bundle build. Fails loud.
 */
public final class PhoneBrowserChallengeLogicTest {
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
        // Challenge detection.
        check("challenge platform url",
                PhoneBrowserChallengeLogic.looksLikeChallengeUrl(
                        "https://example.com/cdn-cgi/challenge-platform/h/b/"
                                + "orchestrate/chl_page/v1?ray=1"), true);
        check("challenge script url",
                PhoneBrowserChallengeLogic.looksLikeChallengeUrl(
                        "https://example.com/cdn-cgi/l/chk_jschl_1"), true);
        check("ordinary url",
                PhoneBrowserChallengeLogic.looksLikeChallengeUrl(
                        "https://example.com/page"), false);
        check("null url",
                PhoneBrowserChallengeLogic.looksLikeChallengeUrl(null),
                false);
        check("just a moment title",
                PhoneBrowserChallengeLogic.looksLikeChallengeTitle(
                        "Just a moment..."), true);
        check("attention required title",
                PhoneBrowserChallengeLogic.looksLikeChallengeTitle(
                        "Attention Required! | Cloudflare"), true);
        check("checking your browser title",
                PhoneBrowserChallengeLogic.looksLikeChallengeTitle(
                        "Checking your browser before accessing"), true);
        check("ordinary title",
                PhoneBrowserChallengeLogic.looksLikeChallengeTitle("Home"),
                false);
        check("null title",
                PhoneBrowserChallengeLogic.looksLikeChallengeTitle(null),
                false);

        // Host.
        checkText("host of a url",
                PhoneBrowserChallengeLogic.hostOf(
                        "https://Example.com/path?x=1"), "example.com");
        checkText("host with credentials and a port",
                PhoneBrowserChallengeLogic.hostOf(
                        "https://user:pw@example.com:8443/x"), "example.com");
        checkText("host of a null url",
                PhoneBrowserChallengeLogic.hostOf(null), "");

        // cf_clearance.
        check("clearance cookie present",
                PhoneBrowserChallengeLogic.hasClearanceCookie(
                        "a=1; cf_clearance=abc123"), true);
        check("clearance cookie absent",
                PhoneBrowserChallengeLogic.hasClearanceCookie("a=1; b=2"),
                false);
        check("clearance cookie of a null header",
                PhoneBrowserChallengeLogic.hasClearanceCookie(null), false);
        check("clearance cookie length",
                PhoneBrowserChallengeLogic.clearanceCookieLength(
                        "a=1; cf_clearance=abc123") == 6, true);
        check("clearance cookie length when absent",
                PhoneBrowserChallengeLogic.clearanceCookieLength("a=1") == 0,
                true);

        // The flow.
        check("clearance stops the flow",
                PhoneBrowserChallengeLogic.nextAction(true, true, false, 0, 0)
                        .equals(PhoneBrowserChallengeLogic.ACTION_STOP_SOLVED),
                true);
        check("a widget is clicked first",
                PhoneBrowserChallengeLogic.nextAction(false, true, false, 0, 0)
                        .equals(PhoneBrowserChallengeLogic.ACTION_TOUCH),
                true);
        check("a second touch is still allowed",
                PhoneBrowserChallengeLogic.nextAction(false, true, false, 1, 0)
                        .equals(PhoneBrowserChallengeLogic.ACTION_TOUCH),
                true);
        check("no touch after the touch was done",
                PhoneBrowserChallengeLogic.nextAction(false, true, true, 1, 0)
                        .equals(PhoneBrowserChallengeLogic.ACTION_RENAVIGATE),
                true);
        check("no touch after two attempts",
                PhoneBrowserChallengeLogic.nextAction(false, true, false, 2, 0)
                        .equals(PhoneBrowserChallengeLogic.ACTION_RENAVIGATE),
                true);
        check("without a widget the url is loaded again",
                PhoneBrowserChallengeLogic.nextAction(false, false, false, 0, 0)
                        .equals(
                                PhoneBrowserChallengeLogic.ACTION_RENAVIGATE),
                true);
        check("three re-navigations are the last",
                PhoneBrowserChallengeLogic.nextAction(false, false, false, 0, 2)
                        .equals(
                                PhoneBrowserChallengeLogic.ACTION_RENAVIGATE),
                true);
        check("a challenge that survives is a failure",
                PhoneBrowserChallengeLogic.nextAction(false, false, false, 0, 3)
                        .equals(
                                PhoneBrowserChallengeLogic.ACTION_STOP_FAILED),
                true);
        check("the re-navigation limit is three",
                PhoneBrowserChallengeLogic.MAX_RENAVIGATIONS == 3, true);
        check("the settle wait is 12s",
                PhoneBrowserChallengeLogic.SETTLE_MS == 12000L, true);

        // Coordinates.
        check("css to device",
                PhoneBrowserChallengeLogic.cssToDevice(100f, 360f, 1080)
                        == 300f, true);
        check("css to device without a viewport",
                PhoneBrowserChallengeLogic.cssToDevice(100f, 0f, 1080) == 0f,
                true);
        check("a point inside the viewport is visible",
                PhoneBrowserChallengeLogic.isPointVisible(10f, 10f, 360f,
                        640f), true);
        check("a point outside the viewport is not visible",
                PhoneBrowserChallengeLogic.isPointVisible(400f, 10f, 360f,
                        640f), false);
        check("a negative point is not visible",
                PhoneBrowserChallengeLogic.isPointVisible(-1f, 10f, 360f,
                        640f), false);
        check("the click point is the frame plus 21",
                PhoneBrowserChallengeLogic.clickX(100f) == 121f, true);
        check("the click point is the frame plus 32",
                PhoneBrowserChallengeLogic.clickY(200f) == 232f, true);

        System.out.println("challenge logic tests: " + passed
                + " passed, " + failed + " failed");
        if (failed > 0) {
            System.out.println("LOUD: challenge logic tests failed");
            System.exit(1);
        }
    }
}
