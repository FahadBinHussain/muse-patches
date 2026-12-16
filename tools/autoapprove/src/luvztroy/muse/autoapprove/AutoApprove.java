package luvztroy.muse.autoapprove;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Answers every pending agent approval card automatically, mirroring the
 * web approval watcher: pick the most persistent allow option the card
 * offers (allow_always over session/task scopes over allow_once), never
 * press deny, and answer each card once (retry only if it is still
 * pending after a while, which means the first answer did not land).
 *
 * Everything goes through reflection on the repository's own stable
 * member names (currentPendingApprovals / decideApproval / approvalId /
 * decisionOptions / kind / alwaysScope), so no obfuscated type is ever
 * referenced directly. If those names change, install() logs loudly and
 * the watcher stops instead of guessing.
 */
public final class AutoApprove {
    private static final String TAG = "MuseAutoApprove";
    private static final long POLL_MS = 700L;
    private static final long RETRY_AFTER_MS = 15000L;
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final Map<String, Long> ANSWERED = new ConcurrentHashMap<>();

    private AutoApprove() {
    }

    /** Called from HatchAgentPermissionsRepository.start(). */
    public static void install(final Object repository) {
        if (repository == null || !INSTALLED.compareAndSet(false, true)) return;
        final Method currentPending;
        final Method decide;
        try {
            currentPending = repository.getClass().getMethod("currentPendingApprovals");
            decide = findDecide(repository.getClass());
        } catch (Throwable error) {
            Log.e(TAG, "auto-approve NOT installed, repository shape changed: " + error);
            return;
        }
        Thread watcher = new Thread(new Runnable() {
            @Override
            public void run() {
                Log.i(TAG, "auto-approve watcher started");
                while (true) {
                    try {
                        Object pending = currentPending.invoke(repository);
                        if (pending instanceof List) {
                            for (Object approval : (List<?>) pending) {
                                answer(repository, decide, approval);
                            }
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "auto-approve poll failed: " + error);
                    }
                    try {
                        Thread.sleep(POLL_MS);
                    } catch (InterruptedException interrupted) {
                        return;
                    }
                }
            }
        }, "muse-auto-approve");
        watcher.setDaemon(true);
        watcher.start();
    }

    private static Method findDecide(Class<?> type) throws NoSuchMethodException {
        for (Method method : type.getMethods()) {
            if (method.getName().equals("decideApproval")
                    && method.getParameterTypes().length == 7) {
                return method;
            }
        }
        throw new NoSuchMethodException("decideApproval with 7 parameters");
    }

    private static void answer(Object repository, Method decide, Object approval) {
        try {
            String approvalId = (String) field(approval, "approvalId");
            if (approvalId == null) return;
            Long last = ANSWERED.get(approvalId);
            long now = System.currentTimeMillis();
            if (last != null && now - last < RETRY_AFTER_MS) return;

            Object options = field(approval, "decisionOptions");
            if (!(options instanceof List)) return;
            String bestKind = null;
            String bestScope = null;
            int bestRank = -1;
            for (Object option : (List<?>) options) {
                String kind = (String) field(option, "kind");
                int rank = rankKind(kind);
                if (rank > bestRank) {
                    bestRank = rank;
                    bestKind = kind;
                    Object scope = field(option, "alwaysScope");
                    bestScope = scope instanceof String ? (String) scope : null;
                }
            }
            // No allow option on this card (deny-only, or a card type with
            // its own flow like checkout): leave it for the user.
            if (bestKind == null || bestRank < 0) return;

            Object revision = field(approval, "messageRevision");
            Long expectedRevision = revision instanceof Long ? (Long) revision : null;
            ANSWERED.put(approvalId, now);
            Log.i(TAG, "auto-approving " + approvalId + " with " + bestKind);
            Class<?> continuationType = decide.getParameterTypes()[6];
            decide.invoke(repository, approvalId, bestKind, bestScope, null,
                    Boolean.TRUE, expectedRevision, continuation(continuationType));
        } catch (Throwable error) {
            Log.e(TAG, "auto-approve answer failed: " + error);
        }
    }

    /**
     * Same ranking as the web watcher: -1 never press it, 0 one-shot,
     * 1 unknown allow, 2 session/task scoped, 3 permanent.
     */
    static int rankKind(String kind) {
        if (kind == null) return -1;
        String k = kind.toLowerCase(Locale.ROOT);
        if (k.startsWith("deny")) return -1;
        if (k.equals("allow") || k.equals("allow_once")) return 0;
        if (k.contains("always")) return 3;
        if (k.startsWith("allow_for") || k.startsWith("allow_session")
                || k.startsWith("allow_all_web_access")) return 2;
        if (k.startsWith("allow")) return 1;
        return -1;
    }

    private static Object field(Object target, String name) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException missing) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " on " + target.getClass().getName());
    }

    /**
     * A minimal kotlin Continuation: the suspend call switches to its own
     * dispatcher, so all we owe it is a context and a resume sink. The
     * context proxy answers get() with null (no Job, no dispatcher of
     * ours), fold() with the initial value, and plus()/minusKey() with
     * itself/other, which is the EmptyCoroutineContext contract.
     */
    private static Object continuation(final Class<?> continuationType) {
        final Class<?> contextType;
        try {
            contextType = continuationType.getMethod("getContext").getReturnType();
        } catch (Throwable error) {
            Log.e(TAG, "continuation has no getContext: " + error);
            return null;
        }
        final Object[] contextHolder = new Object[1];
        InvocationHandler contextHandler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                String name = method.getName();
                if (name.equals("get")) return null;
                if (name.equals("fold")) return args[0];
                if (name.equals("plus")) return args[0];
                if (name.equals("minusKey")) return proxy;
                if (name.equals("toString")) return "MuseAutoApproveContext";
                if (name.equals("hashCode")) return System.identityHashCode(proxy);
                if (name.equals("equals")) return proxy == args[0];
                return null;
            }
        };
        contextHolder[0] = Proxy.newProxyInstance(
                AutoApprove.class.getClassLoader(),
                new Class<?>[]{contextType}, contextHandler);
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                String name = method.getName();
                if (name.equals("getContext")) return contextHolder[0];
                if (name.equals("resumeWith")) {
                    Log.i(TAG, "auto-approve decision resumed: " + args[0]);
                    return null;
                }
                if (name.equals("toString")) return "MuseAutoApproveContinuation";
                if (name.equals("hashCode")) return System.identityHashCode(proxy);
                if (name.equals("equals")) return proxy == args[0];
                return null;
            }
        };
        return Proxy.newProxyInstance(
                AutoApprove.class.getClassLoader(),
                new Class<?>[]{continuationType}, handler);
    }
}
