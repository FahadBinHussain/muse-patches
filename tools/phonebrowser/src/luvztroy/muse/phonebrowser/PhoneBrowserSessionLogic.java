package luvztroy.muse.phonebrowser;

/**
 * Pure decisions for phone browser session persistence (bundle
 * 1.4.22). No Android types, so the unit tests run on any JVM.
 *
 * Scope is ordinary browser behaviour only: persistent cookies,
 * foreground visibility, and waiting for a page to settle before
 * the user interacts with it. Nothing here changes the user
 * agent, hides automation signals, or clicks anything; any
 * site check is solved by the user manually.
 */
public final class PhoneBrowserSessionLogic {
    /** Settle wait after page finish, milliseconds. */
    public static final long SETTLE_MS = 12000L;

    private PhoneBrowserSessionLogic() {
    }

    /** Flush cookies to disk after a finished main-frame load. */
    public static boolean shouldFlushCookies(String finishedUrl) {
        return finishedUrl != null
                && (finishedUrl.startsWith("http://")
                    || finishedUrl.startsWith("https://"));
    }

    /**
     * A settle callback only counts when the page is still the
     * one that finished loading and enough time has passed.
     */
    public static boolean isSettled(String finishedUrl,
                                    String currentUrl,
                                    long elapsedMs) {
        return finishedUrl != null
                && finishedUrl.equals(currentUrl)
                && elapsedMs >= SETTLE_MS;
    }

    /**
     * While the browser is shown in the foreground its WebView
     * must stay VISIBLE; a hidden WebView pauses rendering and
     * page timers. Never force visibility while not shown.
     */
    public static boolean shouldRestoreVisibility(boolean shown,
                                                  boolean windowVisible,
                                                  int visibility,
                                                  int visibleConstant) {
        return shown && windowVisible && visibility != visibleConstant;
    }

    /** Stock already enables these; only repair an actual gap. */
    public static boolean needsRepair(boolean enabled) {
        return !enabled;
    }
}
