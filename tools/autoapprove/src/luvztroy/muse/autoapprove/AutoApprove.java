package luvztroy.muse.autoapprove;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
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
    private static final long RETRY_AFTER_MS = 5000L;
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    // The repository instance can be recreated (reconnect / account
    // switch) while the process lives. install() runs on every
    // repository.start(), so always rebind to the newest instance;
    // polling the first captured instance forever would watch a dead
    // repository whose pending list never sees new cards.
    private static volatile Object currentRepository;
    private static volatile Method currentPendingMethod;
    private static volatile Method currentDecideMethod;
    // v21 obfuscated every repository/member name. Verified against the
    // real 21.0.0.9.138 APK (Meta-signed, versionCode 1062601612):
    // pending = A0O()ArrayList of LX/6Kr (A0L approvalId, A0J revision,
    // A0d decisionOptions list of LX/5Yp: A01 kind, A00 alwaysScope);
    // decide = static A02(SplitFill, repository, Long revision,
    // Long, approvalId, kind, scope, String x5, Continuation).
    private static volatile boolean v21Shape;
    private static final Map<String, Long> ANSWERED = new ConcurrentHashMap<>();

    private AutoApprove() {
    }

    /** Called from HatchAgentPermissionsRepository.start(). */
    public static void install(final Object repository) {
        if (repository == null) return;
        try {
            Method pending;
            Method decide;
            boolean v21 = false;
            try {
                pending = repository.getClass().getMethod("currentPendingApprovals");
                decide = findDecide(repository.getClass());
            } catch (NoSuchMethodException named) {
                pending = findPending21(repository.getClass());
                decide = findDecide21(repository.getClass());
                v21 = true;
            }
            v21Shape = v21;
            boolean rebound = currentRepository != repository;
            currentRepository = repository;
            currentPendingMethod = pending;
            currentDecideMethod = decide;
            if (rebound) Log.i(TAG, "auto-approve bound to repository " + repository);
        } catch (Throwable error) {
            Log.e(TAG, "auto-approve NOT installed, repository shape changed: " + error);
            return;
        }
        if (!INSTALLED.compareAndSet(false, true)) return;
        Thread watcher = new Thread(new Runnable() {
            @Override
            public void run() {
                Log.i(TAG, "auto-approve watcher started");
                while (true) {
                    try {
                        Object repo = currentRepository;
                        Method pendingMethod = currentPendingMethod;
                        Method decide = currentDecideMethod;
                        if (repo != null && pendingMethod != null && decide != null) {
                            Object pending = pendingMethod.invoke(repo);
                            for (Object approval : asList(pending)) {
                                answer(repo, decide, approval);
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

    /** Pending/options may be a List, any Collection, an array, or a
     *  StateFlow-like holder exposing getValue(). Anything else is
     *  logged loudly once per poll shape instead of silently ignored. */
    private static List<Object> asList(Object value) {
        List<Object> out = new ArrayList<>();
        if (value == null) return out;
        if (value instanceof Collection) {
            out.addAll((Collection<?>) value);
            return out;
        }
        if (value.getClass().isArray()) {
            int n = Array.getLength(value);
            for (int i = 0; i < n; i++) out.add(Array.get(value, i));
            return out;
        }
        try {
            Method getValue = value.getClass().getMethod("getValue");
            return asList(getValue.invoke(value));
        } catch (Throwable error) {
            Log.e(TAG, "auto-approve: unrecognised pending shape "
                    + value.getClass().getName());
            return out;
        }
    }

    private static Method findPending21(Class<?> type) throws NoSuchMethodException {
        Method m = type.getMethod("A0O");
        if (m.getReturnType() != java.util.ArrayList.class
                || m.getParameterTypes().length != 0) {
            throw new NoSuchMethodException("A0O()ArrayList shape mismatch");
        }
        return m;
    }

    private static Method findDecide21(Class<?> type) throws NoSuchMethodException {
        for (Method method : type.getMethods()) {
            Class<?>[] params = method.getParameterTypes();
            if (method.getName().equals("A02") && params.length == 13
                    && params[1] == type
                    && params[2] == Long.class && params[3] == Long.class
                    && params[4] == String.class && params[5] == String.class
                    && params[6] == String.class && params[7] == String.class
                    && params[11] == String.class) {
                return method;
            }
        }
        throw new NoSuchMethodException("A02(SplitFill,repo,Long,Long,String x8,Continuation)");
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private static Method findDecide(Class<?> type) throws NoSuchMethodException {
        // Parameter count grows between app versions (11 in v19, 13 in
        // v20): match by name and shape, never by exact count. The first
        // three parameters are always approvalId/decisionKind/alwaysScope
        // strings and the last one is the suspend Continuation.
        for (Method method : type.getMethods()) {
            Class<?>[] params = method.getParameterTypes();
            if (method.getName().equals("decideApproval")
                    && params.length >= 7
                    && params[0] == String.class
                    && params[1] == String.class
                    && params[2] == String.class) {
                return method;
            }
        }
        throw new NoSuchMethodException("decideApproval(String,String,String,...)");
    }

    /**
     * Fill decideApproval arguments by position and type so extra
     * parameters in newer app versions (credential id, fill envelope,
     * payment fields, ...) stay null instead of breaking the call:
     * strings 1-3 are id/kind/scope, later strings null; the boolean is
     * true; the first Long is the expected message revision, later
     * Longs null; the last parameter gets the Continuation proxy.
     */
    private static Object[] decideArgs(Method decide, String approvalId,
                                       String kind, String scope,
                                       Long expectedRevision) {
        Class<?>[] params = decide.getParameterTypes();
        Object[] args = new Object[params.length];
        int strings = 0;
        int longs = 0;
        for (int i = 0; i < params.length; i++) {
            if (i == params.length - 1) {
                args[i] = continuation(params[i]);
            } else if (params[i] == String.class) {
                strings++;
                args[i] = strings == 1 ? approvalId
                        : strings == 2 ? kind
                        : strings == 3 ? scope
                        : null;
            } else if (params[i] == boolean.class || params[i] == Boolean.class) {
                args[i] = Boolean.TRUE;
            } else if (params[i] == Long.class || params[i] == long.class) {
                longs++;
                args[i] = longs == 1 ? expectedRevision : null;
            } else {
                args[i] = null;
            }
        }
        return args;
    }

    private static void answer(Object repository, Method decide, Object approval) {
        try {
            boolean v21 = v21Shape;
            String approvalId = asString(field(approval, v21 ? "A0L" : "approvalId"));
            if (approvalId == null) return;
            // Per-kind toggle: v21 approval item LX/6mr field A01 is the
            // kind enum (LX/6nZ) with a wireValue string, verified on
            // 21.0.0.28.138. Older versions have no verified kind field,
            // so they fall under the "unknown" toggle.
            String wireKind = null;
            if (v21) {
                try {
                    Object kindEnum = field(approval, "A01");
                    if (kindEnum != null) wireKind = asString(field(kindEnum, "wireValue"));
                } catch (Throwable error) {
                    Log.e(TAG, "auto-approve: kind field unreadable: " + error);
                }
            }
            if (!AutoApproveSettings.isEnabled(wireKind)) {
                Log.i(TAG, "auto-approve: leaving card " + approvalId
                        + " for user, kind=" + wireKind
                        + (AutoApproveSettings.isNever(wireKind)
                                ? " (checkout/purchase, not auto-approvable)"
                                : " (toggle off)"));
                return;
            }
            Long last = ANSWERED.get(approvalId);
            long now = System.currentTimeMillis();
            if (last != null && now - last < RETRY_AFTER_MS) return;

            List<Object> options = asList(field(approval, v21 ? "A0d" : "decisionOptions"));
            if (options.isEmpty()) {
                Log.e(TAG, "auto-approve: card " + approvalId + " has no decisionOptions");
                return;
            }
            String bestKind = null;
            String bestScope = null;
            int bestRank = -1;
            for (Object option : options) {
                String kind = asString(field(option, v21 ? "A01" : "kind"));
                int rank = rankKind(kind);
                if (rank > bestRank) {
                    bestRank = rank;
                    bestKind = kind;
                    bestScope = asString(field(option, v21 ? "A00" : "alwaysScope"));
                }
            }
            // No allow option on this card (deny-only, or a card type with
            // its own flow like checkout): leave it for the user.
            if (bestKind == null || bestRank < 0) {
                Log.e(TAG, "auto-approve: no allow kind on card " + approvalId
                        + ", kinds=" + kindsOf(options));
                return;
            }

            Object revision = field(approval, v21 ? "A0J" : "messageRevision");
            Long expectedRevision = revision instanceof Long ? (Long) revision : null;
            ANSWERED.put(approvalId, now);
            Log.i(TAG, "auto-approving " + approvalId + " with " + bestKind);
            try {
                if (v21) {
                    Class<?>[] params = decide.getParameterTypes();
                    decide.invoke(null, null, repository, expectedRevision, null,
                            approvalId, bestKind, bestScope,
                            null, null, null, null, null,
                            continuation(params[params.length - 1]));
                } else {
                    decide.invoke(repository,
                            decideArgs(decide, approvalId, bestKind, bestScope, expectedRevision));
                }
            } catch (Throwable error) {
                // Do not block the retry window on a synchronous failure.
                ANSWERED.remove(approvalId);
                throw error;
            }
        } catch (Throwable error) {
            Log.e(TAG, "auto-approve answer failed: " + error);
        }
    }

    private static String kindsOf(List<Object> options) {
        StringBuilder sb = new StringBuilder();
        for (Object option : options) {
            try {
                if (sb.length() > 0) sb.append(',');
                sb.append(asString(field(option, "kind")));
            } catch (Throwable error) {
                sb.append('?');
            }
        }
        return sb.toString();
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
