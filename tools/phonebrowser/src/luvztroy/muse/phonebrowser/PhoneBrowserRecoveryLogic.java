package luvztroy.muse.phonebrowser;

/**
 * Pure decision logic for phone-browser recovery (bundle 1.4.23),
 * kept Android-free so unit tests can pin it.
 *
 * Long-background failure modes the 1.4.21 single-shot recovery
 * missed, each mapped to a rule here:
 * - Process death while backgrounded: the fresh process has
 *   wasBackgrounded=false, so a foreground-return-only trigger
 *   never fires. First activity start in a fresh process is a
 *   recovery trigger too.
 * - Gateway socket dead after a long background (Doze/NAT): the
 *   snapshot build (HatchNodeClient.A08) silently skips unless
 *   the connection state is connected (LX/6b3), so one attempt
 *   1.5s after return can land before reconnect and nothing
 *   retries. Recovery retries on a bounded schedule until a
 *   registration send is actually observed after the trigger.
 * - Short background with a live connection: the first attempt
 *   observes the send and the loop stops, no spam.
 */
public final class PhoneBrowserRecoveryLogic {
    /** Retry delays after a trigger, milliseconds. */
    public static final long[] RETRY_DELAYS_MS =
            {1500L, 8000L, 25000L, 60000L};

    private PhoneBrowserRecoveryLogic() {
    }

    /**
     * Trigger decision for an activity-started event.
     * Returns "foreground-return", "process-start", or null.
     */
    public static String trigger(boolean wasBackgrounded,
            boolean firstStartInProcess) {
        if (wasBackgrounded) {
            return "foreground-return";
        }
        if (firstStartInProcess) {
            return "process-start";
        }
        return null;
    }

    /**
     * Whether another recovery attempt should be scheduled.
     * attempt is the zero-based index of the attempt that just
     * ran; sentObserved means a registration send was seen at or
     * after the trigger time.
     */
    public static boolean shouldRetry(int attempt,
            boolean sentObserved) {
        if (sentObserved) {
            return false;
        }
        return attempt + 1 < RETRY_DELAYS_MS.length;
    }

    /** Delay before the given zero-based attempt. */
    public static long delayForAttempt(int attempt) {
        if (attempt < 0) {
            return RETRY_DELAYS_MS[0];
        }
        if (attempt >= RETRY_DELAYS_MS.length) {
            return RETRY_DELAYS_MS[RETRY_DELAYS_MS.length - 1];
        }
        return RETRY_DELAYS_MS[attempt];
    }

    /**
     * A registration send counts as recovery proof only when it
     * happened at or after the trigger; a send from before a
     * long background proves nothing about the current socket.
     */
    public static boolean sentAfterTrigger(long lastSendAtMs,
            long triggerAtMs) {
        return lastSendAtMs >= triggerAtMs && triggerAtMs > 0;
    }
}
