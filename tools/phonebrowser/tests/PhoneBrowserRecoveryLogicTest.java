package luvztroy.muse.phonebrowser;

/** Unit tests for PhoneBrowserRecoveryLogic (bundle 1.4.23). */
public final class PhoneBrowserRecoveryLogicTest {
    private static int checks;

    private static void check(boolean condition, String name) {
        checks++;
        if (!condition) {
            throw new AssertionError("FAIL: " + name);
        }
        System.out.println("PASS " + name);
    }

    public static void main(String[] args) {
        // Trigger decisions.
        check("foreground-return".equals(
                PhoneBrowserRecoveryLogic.trigger(true, false)),
                "background return triggers recovery");
        check("foreground-return".equals(
                PhoneBrowserRecoveryLogic.trigger(true, true)),
                "background return wins over process start");
        check("process-start".equals(
                PhoneBrowserRecoveryLogic.trigger(false, true)),
                "fresh process first start triggers recovery");
        check(PhoneBrowserRecoveryLogic.trigger(false, false)
                == null,
                "ordinary activity start does not trigger");

        // Retry schedule: bounded, stops on observed send.
        check(PhoneBrowserRecoveryLogic.shouldRetry(0, false),
                "retry after first attempt without send");
        check(PhoneBrowserRecoveryLogic.shouldRetry(2, false),
                "retry after third attempt without send");
        check(!PhoneBrowserRecoveryLogic.shouldRetry(3, false),
                "retry schedule is bounded");
        check(!PhoneBrowserRecoveryLogic.shouldRetry(0, true),
                "observed send stops retries immediately");
        check(!PhoneBrowserRecoveryLogic.shouldRetry(3, true),
                "observed send stops retries at the end");

        // Delays grow and clamp.
        check(PhoneBrowserRecoveryLogic.delayForAttempt(0)
                < PhoneBrowserRecoveryLogic.delayForAttempt(1),
                "delays grow");
        check(PhoneBrowserRecoveryLogic.delayForAttempt(99)
                == PhoneBrowserRecoveryLogic.delayForAttempt(3),
                "delay clamps at last step");
        check(PhoneBrowserRecoveryLogic.delayForAttempt(-1)
                == PhoneBrowserRecoveryLogic.delayForAttempt(0),
                "negative attempt clamps to first delay");

        // Send proof must postdate the trigger.
        check(PhoneBrowserRecoveryLogic.sentAfterTrigger(2000, 1000),
                "send after trigger counts");
        check(PhoneBrowserRecoveryLogic.sentAfterTrigger(1000, 1000),
                "send at trigger counts");
        check(!PhoneBrowserRecoveryLogic.sentAfterTrigger(500, 1000),
                "stale pre-background send does not count");
        check(!PhoneBrowserRecoveryLogic.sentAfterTrigger(0, 1000),
                "no send does not count");
        check(!PhoneBrowserRecoveryLogic.sentAfterTrigger(2000, 0),
                "no trigger does not count");

        System.out.println("recovery logic tests pass: "
                + checks + " checks");
    }
}
