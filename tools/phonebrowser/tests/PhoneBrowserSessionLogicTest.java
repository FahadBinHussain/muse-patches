package luvztroy.muse.phonebrowser;

/**
 * Unit tests for PhoneBrowserSessionLogic (bundle 1.4.22).
 * Plain JVM, no framework: run via tools/phonebrowser/run_tests.sh,
 * which build.sh runs before every bundle build. Fails loud.
 */
public final class PhoneBrowserSessionLogicTest {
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

    public static void main(String[] args) {
        // Cookie flush: only real web pages persist a session.
        check("flush https page",
                PhoneBrowserSessionLogic.shouldFlushCookies(
                        "https://example.com/"), true);
        check("flush http page",
                PhoneBrowserSessionLogic.shouldFlushCookies(
                        "http://example.com/"), true);
        check("no flush about:blank",
                PhoneBrowserSessionLogic.shouldFlushCookies(
                        "about:blank"), false);
        check("no flush null",
                PhoneBrowserSessionLogic.shouldFlushCookies(null),
                false);
        check("no flush marker url",
                PhoneBrowserSessionLogic.shouldFlushCookies(
                        "https://muse-desktop-mode.invalid/on"), true);

        // Settle: same page, full wait elapsed.
        check("settled after full wait",
                PhoneBrowserSessionLogic.isSettled(
                        "https://example.com/", "https://example.com/",
                        PhoneBrowserSessionLogic.SETTLE_MS), true);
        check("not settled before wait",
                PhoneBrowserSessionLogic.isSettled(
                        "https://example.com/", "https://example.com/",
                        PhoneBrowserSessionLogic.SETTLE_MS - 1), false);
        check("not settled after navigation away",
                PhoneBrowserSessionLogic.isSettled(
                        "https://example.com/", "https://other.example/",
                        PhoneBrowserSessionLogic.SETTLE_MS), false);
        check("not settled null finished",
                PhoneBrowserSessionLogic.isSettled(
                        null, "https://example.com/",
                        PhoneBrowserSessionLogic.SETTLE_MS), false);
        check("settle wait is 12s",
                PhoneBrowserSessionLogic.SETTLE_MS == 12000L, true);

        // Visibility: restore only while shown in the foreground.
        int visible = 0;   // View.VISIBLE
        int gone = 8;      // View.GONE
        check("restore hidden shown webview",
                PhoneBrowserSessionLogic.shouldRestoreVisibility(
                        true, true, gone, visible), true);
        check("keep visible shown webview",
                PhoneBrowserSessionLogic.shouldRestoreVisibility(
                        true, true, visible, visible), false);
        check("never force when not shown",
                PhoneBrowserSessionLogic.shouldRestoreVisibility(
                        false, true, gone, visible), false);
        check("never force when window hidden",
                PhoneBrowserSessionLogic.shouldRestoreVisibility(
                        true, false, gone, visible), false);

        // Repair: stock-enabled settings are left alone.
        check("repair disabled setting",
                PhoneBrowserSessionLogic.needsRepair(false), true);
        check("leave enabled setting",
                PhoneBrowserSessionLogic.needsRepair(true), false);

        System.out.println("session logic tests: " + passed
                + " passed, " + failed + " failed");
        if (failed > 0) {
            System.out.println("LOUD: session logic tests failed");
            System.exit(1);
        }
    }
}
