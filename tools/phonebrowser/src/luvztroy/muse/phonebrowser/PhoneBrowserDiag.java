package luvztroy.muse.phonebrowser;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * Loud diagnostic capture for the phone-browser path. Every
 * stage and failure is recorded in a bounded timestamped trail,
 * written to logcat, and overwritten into phone-browser-diag.txt
 * in the app external files dir (internal files dir fallback).
 * Bundle 1.4.17 removes all clipboard writes: the inventory loop
 * copied the trail at every stage and constantly overwrote the
 * user's clipboard. The diag file keeps the same furthest-stage
 * snapshot without touching the clipboard. CrashClipboard is a
 * separate patch and still copies only on an actual crash.
 */
public final class PhoneBrowserDiag {
    private static final String TAG = "MusePhoneBrowser";
    private static final ArrayDeque<String> TRAIL = new ArrayDeque<>();
    private static Context appContext;
    // Strong references (1.4.23): both are process singletons,
    // and a WeakReference could be collected during a long
    // background, leaving recovery with not-captured instances.
    private static Object nodeClientRef;
    private static Object runtimeRef;
    private static Object identityRef;
    private static boolean recoveryInstalled;
    private static int startedActivities;
    private static boolean wasBackgrounded;
    private static boolean sawFirstStart;
    private static long backgroundedAtMs;
    private static long lastRegistrationSendAtMs;

    private PhoneBrowserDiag() {
    }

    public static void attach(Context context) {
        try {
            appContext = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
        } catch (Throwable ignored) {
        }
        record("diag attached");
        installForegroundRecovery();
    }

    /**
     * Bundle 1.4.21: leaving the app makes the phone browser
     * unavailable and returning does not restore it; only a
     * recents swipe + reopen (fresh process) does. Dex-verified
     * gaps that together explain it (21.0.0.28.138): the
     * foreground re-snapshot collector (LX/7Q3) only re-registers
     * when the permission set changed (LX/6Ny.A02), never on
     * foreground alone; HatchNodeClient.A08 skips re-sending an
     * unchanged snapshot (cache field A0a, pair of connection
     * generation + params); LocalBrowserRuntime eligibility
     * reads a withdrawn AtomicBoolean (A0G, A0K returns
     * "withdrawn") that only engine prepare clears; and the
     * gateway foreground service (LX/6fe.A02 start) has no
     * foreground-return restart trigger. A fresh process resets
     * all four, which is exactly the swipe-reopen workaround.
     * On return from background, redo what a fresh process does:
     * clear withdrawn (unless runtime disabled A0W), clear the
     * snapshot cache, re-snapshot via NodeClient.A0W, and ensure
     * the foreground service is started. Every step is recorded
     * loudly; a missing captured instance is named, never
     * silently skipped. Instances are captured from the existing
     * diag hooks (registration build p0 = NodeClient, reregister
     * p0 = Runtime), so no new stock hook is added.
     */
    /** Called from AuraApplication.onCreate (this = Application);
     *  attachBaseContext context is not an Application, proven by
     *  emulator logcat 1.4.21 first run. */
    public static void installForegroundRecovery(Context context) {
        try {
            if (context != null) {
                appContext = context.getApplicationContext() != null
                        ? context.getApplicationContext() : context;
            }
        } catch (Throwable ignored) {
        }
        installForegroundRecovery();
    }

    private static void installForegroundRecovery() {
        try {
            if (recoveryInstalled || appContext == null) {
                return;
            }
            Context app = appContext.getApplicationContext();
            if (!(app instanceof Application)) {
                app = appContext;
            }
            if (!(app instanceof Application)) {
                record("foreground recovery NOT installed: "
                        + "no Application context");
                return;
            }
            recoveryInstalled = true;
            ((Application) app).registerActivityLifecycleCallbacks(
                    new Application.ActivityLifecycleCallbacks() {
                        @Override public void onActivityCreated(
                                Activity a, Bundle b) { }
                        @Override public void onActivityStarted(
                                Activity a) {
                            startedActivities++;
                            boolean first = !sawFirstStart;
                            sawFirstStart = true;
                            String trigger = PhoneBrowserRecoveryLogic
                                    .trigger(wasBackgrounded, first);
                            if (trigger != null) {
                                long bgMs = wasBackgrounded
                                        && backgroundedAtMs > 0
                                        ? android.os.SystemClock
                                                .elapsedRealtime()
                                                - backgroundedAtMs
                                        : -1;
                                wasBackgrounded = false;
                                record("browser recovery trigger="
                                        + trigger
                                        + " backgroundMs=" + bgMs);
                                scheduleRecovery(trigger, 0,
                                        System.currentTimeMillis());
                            }
                        }
                        @Override public void onActivityResumed(
                                Activity a) { }
                        @Override public void onActivityPaused(
                                Activity a) { }
                        @Override public void onActivityStopped(
                                Activity a) {
                            startedActivities--;
                            if (startedActivities <= 0) {
                                startedActivities = 0;
                                wasBackgrounded = true;
                                backgroundedAtMs = android.os
                                        .SystemClock.elapsedRealtime();
                                record("app backgrounded");
                            }
                        }
                        @Override public void onActivitySaveInstanceState(
                                Activity a, Bundle b) { }
                        @Override public void onActivityDestroyed(
                                Activity a) { }
                    });
            record("foreground recovery installed");
            Log.i(TAG, "foreground recovery installed");
        } catch (Throwable t) {
            record("foreground recovery install FAILED: " + t);
        }
    }

    private static void scheduleRecovery(final String trigger,
            final int attempt, final long triggerAtMs) {
        new Handler(Looper.getMainLooper()).postDelayed(
                new Runnable() {
                    @Override public void run() {
                        foregroundRecovery(trigger, attempt,
                                triggerAtMs);
                    }
                }, PhoneBrowserRecoveryLogic
                        .delayForAttempt(attempt));
    }

    /**
     * Bundle 1.4.23: long-background recovery. 1.4.21 ran once,
     * 1.5s after a foreground return, and only on that trigger.
     * Dex-verified gaps that break exactly the long case:
     * HatchNodeClient.A08 builds/sends the snapshot only when
     * the gateway connection state is connected (LX/6b3), else
     * it silently skips; after a long background the socket is
     * commonly dead (Doze/NAT) and reconnect takes longer than
     * 1.5s, so the single attempt landed in the skip and
     * nothing retried. Process death while backgrounded also
     * reset wasBackgrounded, so no trigger fired at all on the
     * recents-restore path. Now: trigger on foreground return
     * AND first start of a fresh process, retry on a bounded
     * schedule until a registration send is observed after the
     * trigger, log the connection state + generation on every
     * attempt, and resolve missing instances through the stock
     * static getters (NodeClient.A02 / Runtime.A00) using the
     * captured identity (LX/4ue).
     */
    private static void foregroundRecovery(String trigger,
            int attempt, long triggerAtMs) {
        boolean sent = PhoneBrowserRecoveryLogic
                .sentAfterTrigger(lastRegistrationSendAtMs,
                        triggerAtMs);
        StringBuilder out = new StringBuilder("FOREGROUND RECOVERY");
        out.append(" trigger=").append(trigger)
                .append(" attempt=").append(attempt)
                .append(" sentObserved=").append(sent);
        resolveInstances(out);
        try {
            Object runtime = runtimeRef;
            if (runtime == null) {
                out.append(" runtime=not-captured");
            } else {
                Object disabled = getField(runtime, "A0W");
                Object withdrawn = getField(runtime, "A0G");
                out.append(" runtimeDisabled=").append(disabled);
                if (withdrawn instanceof AtomicBoolean) {
                    boolean was = ((AtomicBoolean) withdrawn).get();
                    out.append(" withdrawnWas=").append(was);
                    if (!Boolean.TRUE.equals(disabled) && was) {
                        ((AtomicBoolean) withdrawn).set(false);
                        out.append(" withdrawnCleared=true");
                    }
                }
            }
        } catch (Throwable t) {
            out.append(" runtimeStepFailed=").append(t);
        }
        try {
            Object client = nodeClientRef;
            if (client == null) {
                out.append(" nodeClient=not-captured");
            } else {
                out.append(" connection=")
                        .append(connectionStateOf(client));
                java.lang.reflect.Field cache =
                        client.getClass().getDeclaredField("A0a");
                cache.setAccessible(true);
                out.append(" snapshotCacheWas=")
                        .append(cache.get(client) != null);
                cache.set(client, null);
                client.getClass().getDeclaredMethod("A0W")
                        .invoke(client);
                out.append(" reSnapshotRequested=true");
            }
        } catch (Throwable t) {
            out.append(" nodeClientStepFailed=").append(t);
        }
        try {
            Class<?> fgs = Class.forName("X.6fe");
            Object started = fgs.getDeclaredMethod("A02",
                    Context.class, Integer.class, String.class,
                    boolean.class, boolean.class).invoke(null,
                    appContext, null, "foreground_recovery",
                    true, true);
            out.append(" foregroundServiceStart=").append(started);
        } catch (Throwable t) {
            out.append(" foregroundServiceStepFailed=").append(t);
        }
        boolean retry = PhoneBrowserRecoveryLogic
                .shouldRetry(attempt, sent);
        out.append(" retry=").append(retry);
        report(out.toString());
        Log.i(TAG, out.toString());
        if (retry) {
            scheduleRecovery(trigger, attempt + 1, triggerAtMs);
        }
    }

    /** Fill missing captured instances via stock static getters. */
    private static void resolveInstances(StringBuilder out) {
        try {
            if (identityRef == null && runtimeRef != null) {
                identityRef = getField(runtimeRef, "A09");
            }
            if (identityRef == null && nodeClientRef != null) {
                identityRef = getField(nodeClientRef, "A0K");
            }
            if (identityRef == null) {
                out.append(" identity=not-captured");
                return;
            }
            if (nodeClientRef == null && appContext != null) {
                Class<?> clientCls = Class.forName(
                        "com.facebook.aura.nodes.HatchNodeClient");
                for (java.lang.reflect.Method m
                        : clientCls.getDeclaredMethods()) {
                    if (m.getName().equals("A02")
                            && m.getParameterTypes().length == 2) {
                        m.setAccessible(true);
                        nodeClientRef = m.invoke(null, appContext,
                                identityRef);
                        out.append(" nodeClientResolved=")
                                .append(nodeClientRef != null);
                        break;
                    }
                }
            }
            if (runtimeRef == null) {
                Class<?> runtimeCls = Class.forName(
                        "com.facebook.aura.localbrowser"
                                + ".LocalBrowserRuntime");
                for (java.lang.reflect.Method m
                        : runtimeCls.getDeclaredMethods()) {
                    if (m.getName().equals("A00")
                            && m.getParameterTypes().length == 1
                            && java.lang.reflect.Modifier
                                    .isStatic(m.getModifiers())) {
                        m.setAccessible(true);
                        runtimeRef = m.invoke(null, identityRef);
                        out.append(" runtimeResolved=")
                                .append(runtimeRef != null);
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            out.append(" resolveFailed=").append(t);
        }
    }

    /** Gateway connection state class + generation, or a label. */
    private static String connectionStateOf(Object client) {
        try {
            Object backend = getField(client, "A0Y");
            if (backend == null) {
                return "no-backend";
            }
            Object flow = getField(backend, "A03");
            Object value = flow.getClass()
                    .getMethod("getValue").invoke(flow);
            if (value == null) {
                return "null";
            }
            String name = value.getClass().getName();
            Object gen = null;
            try {
                gen = getField(value, "A00");
            } catch (Throwable ignored) {
            }
            return name + " gen=" + gen;
        } catch (Throwable t) {
            return "unreadable:" + t;
        }
    }

    public static synchronized void record(String stage) {
        String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
                .format(new Date()) + " " + stage;
        TRAIL.addLast(line);
        while (TRAIL.size() > 200) {
            TRAIL.removeFirst();
        }
        Log.e(TAG, "diag " + line);
    }

    /**
     * Bundle 1.4.24: the Cloudflare challenge trail has to reach
     * phone-browser-diag.txt, not only logcat, so the phone proof
     * (detected, settled, touched, re-navigated, cf_clearance) can
     * be read off the file after the run. Same writer as every
     * other failure report: trail + logcat + diag file, never the
     * clipboard.
     */
    public static void challenge(String stage) {
        report(stage);
    }

    // Earlier-stage markers: each writes the full trail to the
    // diag file, so a lost task leaves a snapshot of the furthest
    // stage reached. Never the clipboard (bundle 1.4.17).

    /** HatchNodeClient.A08 registration snapshot build/send entry. */
    public static void markRegistrationBuild(Object o) {
        nodeClientRef = o;
        report("REGISTRATION build entry (NodeClient A08)");
    }

    /** HatchClientCapabilitiesProtocol.A02 register_capabilities send. */
    public static void markRegistrationSend(Object o) {
        lastRegistrationSendAtMs = System.currentTimeMillis();
        report("REGISTRATION send entry (protocol A02)");
    }

    /** HatchNodeClient.A09 register loop entry; trail only. */
    public static void markRegisterLoop(Object o) {
        record("register loop entry (NodeClient A09)");
    }

    /** LocalBrowserRuntime.A08 reregister request entry. */
    public static void markReregister(Object o) {
        runtimeRef = o;
        report("REREGISTER requested (Runtime A08)");
    }

    /** LocalBrowserRuntime.A0A static; trail only. */
    public static void markRuntimeA0A(Object o) {
        record("runtime A0A");
    }

    /** Endpoint/node handler construction; trail only. */
    public static void markHandlerCreated(Object o) {
        record("browser node handler created");
    }

    /**
     * LocalBrowserTelemetry.A05 static telemetry sink. The
     * local_browser_eligibility status_check event carries the
     * exact result/reason/tasks_allowed/engine_state map computed
     * for registration; write it to the diag file.
     */
    public static void telemetry(Object sink, Long when, String event,
            String sub, Map<?, ?> map) {
        if (event == null || !event.contains("local_browser")) {
            return;
        }
        // Every local-browser telemetry event writes the trail
        // to the diag file; command_failure / engine_load maps carry the
        // exact failure the server sees.
        report("TELEMETRY " + event + "/" + sub + " " + map);
    }

    /**
     * Generic flow collector value (LX/7Q3 emit). Only gateway
     * connection-state values matter: X.6b3 connected (dispatcher
     * owner job + generation set, registration starts), X.6b4 and
     * X.6b1 disconnected (owner cleared, dispatch falls back).
     * Every other flow value is ignored.
     */
    public static void connectionState(Object value) {
        if (value == null) {
            return;
        }
        String name = value.getClass().getName();
        if (name.equals("X.6b3") || name.equals("X.6b4")
                || name.equals("X.6b1")) {
            report("CONNECTION STATE " + name);
        }
    }

    /**
     * HatchNodeClient.A0I client.invoke frame entry. Extracts only
     * command and invoke id from the params map, never the full
     * params. Browser commands write the trail to the diag file;
     * other commands are trail-only.
     */
    public static void invokeFrame(Object client, Object json) {
        String command = null;
        String invokeId = null;
        try {
            if (json instanceof Map) {
                Map<?, ?> root = (Map<?, ?>) json;
                Object params = root.get("params");
                Map<?, ?> map = params instanceof Map
                        ? (Map<?, ?>) params : root;
                Object cmd = map.get("command");
                if (cmd == null) {
                    cmd = map.get("command_id");
                }
                command = cmd == null ? null : String.valueOf(cmd);
                Object id = map.get("invoke_id");
                if (id == null) {
                    id = map.get("request_id");
                }
                if (id == null) {
                    id = map.get("id");
                }
                invokeId = id == null ? null : String.valueOf(id);
            }
        } catch (Throwable ignored) {
        }
        String line = "INVOKE frame command=" + command
                + " invokeId=" + invokeId;
        if (command != null && command.contains("browser")) {
            report(line);
        } else {
            record(line);
        }
    }

    /**
     * HatchNodeInvocationDispatcher$dispatch$2 entry: handler
     * lookup already done, GatewayWorkLease dispatch starting.
     * Reads command/id/handler fields by reflection.
     */
    public static void dispatchEntry(Object dispatch) {
        String command = field(dispatch, "$command");
        String id = field(dispatch, "$id");
        String handler = field(dispatch, "$handler");
        report("DISPATCH entry command=" + command + " id=" + id
                + " handler=" + handler);
        resumeCheck("dispatch", dispatch);
    }

    /**
     * Bundle 1.4.15: on device (1.4.14) every inventory invoke
     * resumes through AGJ and dispatch with no RESULT (DCV
     * constructor), no endpoint-failure constructor and no
     * runtime A05 create marker, so a generic Throwable is
     * propagating out of the handler uncaught (AGJ only catches
     * EndpointFailure/Serialization/Api/CharacterCoding) and
     * the server retries inventory until the task is lost to
     * cloud. Coroutine resume re-enters invokeSuspend/AGJ with
     * the failure in the continuation result field; read it and
     * write the exact stack to the diag file.
     */
    public static void resumeCheck(String where, Object cont) {
        // 1.4.16: continuation result fields are obfuscated
        // (CcJ.A03 etc, not "result") and the value is a kotlin
        // Result.Failure wrapper, not a Throwable, so the 1.4.15
        // capture never fired on device. Scan every field for a
        // Throwable or a Failure wrapper (its exception field).
        try {
            Class<?> cls = cont.getClass();
            while (cls != null) {
                for (java.lang.reflect.Field f
                        : cls.getDeclaredFields()) {
                    try {
                        f.setAccessible(true);
                        Object value = f.get(cont);
                        Throwable found = unwrap(value);
                        if (found != null) {
                            report("THROWABLE at " + where
                                    + " resume field " + f.getName()
                                    + ": " + stack(found));
                            return;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                cls = cls.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
    }

    private static Throwable unwrap(Object value) {
        if (value instanceof Throwable) {
            return (Throwable) value;
        }
        if (value != null && value.getClass().getName()
                .endsWith("Result$Failure")) {
            try {
                java.lang.reflect.Field f = value.getClass()
                        .getDeclaredField("exception");
                f.setAccessible(true);
                Object e = f.get(value);
                if (e instanceof Throwable) {
                    return (Throwable) e;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** Handler AGJ entry with continuation (handler, b9i, cont). */
    public static void agjEntry(Object handler, Object b9i,
            Object cont) {
        report("dispatch AGJ received (endpoint handler)");
        resumeCheck("AGJ", cont);
    }

    /**
     * Endpoint A0A inventory entry (endpoint, b9i, cont, deadline
     * is not passed). Dump the SDK-capabilities gate inputs:
     * DCZ/DCa (generation + boolean), endpoint websocket
     * generation A0J, invoke generation B9I.A00, blocked-policy
     * engine/policyBytes. On device endpoint A05/runtime A0J
     * never fired, so the gate (DCa != null && DCa.A01 &&
     * DCa.A00 == B9I.A00) was false despite the 1.4.13 boolean
     * force; 1.4.15 also NOPs the gate branches in A0A and the
     * mutate path A04 so SDK capabilities are always included.
     */
    public static void endpointGate(Object endpoint, Object b9i) {
        StringBuilder out = new StringBuilder("endpoint A0A gate");
        try {
            Object dcz = getField(endpoint, "A0A");
            Object dca = dcz == null ? null : getField(dcz, "A00");
            out.append(" dca=").append(dca == null ? "null"
                    : "gen=" + getField(dca, "A00")
                            + " bool=" + getField(dca, "A01"));
            out.append(" endpointGen=").append(getField(endpoint, "A0J"));
            out.append(" invokeGen=").append(b9i == null ? "resume"
                    : getField(b9i, "A00"));
            Object blocked = getField(endpoint, "A08");
            out.append(" blockedEngine=")
                    .append(blocked != null
                            && getField(blocked, "A00") != null);
            Object bytes = blocked == null ? null
                    : getField(blocked, "A02");
            out.append(" policyBytes=").append(bytes == null ? "null"
                    : java.lang.reflect.Array.getLength(bytes));
        } catch (Throwable t) {
            out.append(" unreadable=").append(t);
        }
        report(out.toString());
    }

    private static Object getField(Object target, String name)
            throws Exception {
        java.lang.reflect.Field f =
                target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static String field(Object target, String name) {
        try {
            java.lang.reflect.Field f =
                    target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            Object value = f.get(target);
            return value == null ? "null"
                    : value instanceof String ? (String) value
                    : value.getClass().getName();
        } catch (Throwable t) {
            return "(unreadable " + t + ")";
        }
    }

    // Stage entry markers; argument is p0 of the hooked method,
    // unused, present only so the hook needs no free register.
    public static void markDispatch(Object o) {
        report("dispatch AGJ received (endpoint handler)");
    }
    public static void markEndpointA02(Object o) { report("endpoint A02"); }
    public static void markEndpointA03(Object o) { report("endpoint A03"); }
    public static void markEndpointA04(Object o) { report("endpoint A04"); }
    public static void markEndpointA0A(Object o) { record("endpoint A0A"); }
    public static void markEndpointA0F(Object o) { record("endpoint A0F stale-check"); }
    public static void markRuntimeSession(Object o) { report("runtime A01 session create"); }
    public static void markRuntimeLoad(Object o) { record("runtime A03 engine load"); }
    public static void markRuntimePrepare(Object o) {
        runtimeRef = o;
        record("runtime A04 engine prepare");
    }
    public static void markRuntimeCreate(Object o) { report("runtime A05 engine create"); }
    public static void markConnectionPrepare(Object o) { report("connection A0F prepare"); }
    public static void markConnectionA03(Object o) { report("connection A03"); }


    // Bundle 1.4.12: on device (1.4.11) registration is eligible
    // and the server repeatedly invokes browser.endpoint.v1;
    // each invoke reaches AGJ -> endpoint A0A (browser.task.
    // inventory) -> runtime A04 prepare and completes in ~0.3s
    // with no failure constructor and no session/create, then
    // the server invokes inventory again and the task is lost
    // to cloud. Capture exactly what the server sends (method
    // + params), exactly what we return (DCV result json), and
    // the registration metadata map, so the loop reason is
    // read, not guessed.

    private static String trunc(Object value, int max) {
        String text = String.valueOf(value);
        return text.length() <= max ? text
                : text.substring(0, max) + "...[truncated "
                        + text.length() + " chars]";
    }

    /** Handler A04 router entry (handler, b9i, requestId, map,
     *  continuation, json, deadlineElapsedRealtime). */
    public static void handlerRouter(Object handler, Object b9i,
            String requestId, Map<?, ?> map, Object cont,
            Object json, long deadline) {
        Object method = null;
        Object params = null;
        try {
            if (json instanceof Map) {
                Map<?, ?> root = (Map<?, ?>) json;
                method = root.get("method");
                params = root.get("params");
            }
        } catch (Throwable ignored) {
        }
        report("ROUTER method=" + method + " requestId=" + requestId
                + " deadline=" + deadline
                + " params=" + trunc(params, 1500));
    }

    /** DCV result wrapper constructor arg (result JsonObject).
     *  1.4.13: keys + scalar fields only; full json blew the
     *  200-line trail/clipboard and RESULT never survived paste. */
    public static void resultJson(Object json) {
        StringBuilder out = new StringBuilder("RESULT");
        try {
            Object result = json instanceof Map
                    ? ((Map<?, ?>) json).get("result") : null;
            Object target = result instanceof Map ? result : json;
            if (target instanceof Map) {
                for (Map.Entry<?, ?> e : ((Map<?, ?>) target).entrySet()) {
                    Object v = e.getValue();
                    out.append(' ').append(e.getKey()).append('=');
                    if (v instanceof Map) {
                        out.append('{').append(((Map<?, ?>) v).keySet()).append('}');
                    } else if (v instanceof java.util.Collection) {
                        out.append('[').append(((java.util.Collection<?>) v).size()).append(']');
                    } else {
                        out.append(trunc(v, 80));
                    }
                }
            } else {
                out.append(' ').append(trunc(json, 500));
            }
        } catch (Throwable t) {
            out.append(" unreadable=").append(t);
        }
        report(trunc(out.toString(), 1800));
    }

    /** Registration params object; dump browser_endpoint_*
     *  metadata entries and boolean fields by reflection.
     *  1.4.14 fix: dex-verified LX/7VY case 3 sets
     *  browser_endpoint_client_default from MC flag
     *  C11916lh.A02 and browser_endpoint_background_start from
     *  the foreground-service state flow LX/7N9.A01. On device
     *  (1.4.13) both registered false while client_enabled was
     *  true, and the server then only ever sent
     *  browser.task.inventory, never the blocked_policy /
     *  register / create_target mutations, so policyBytes stayed
     *  null and every task was lost to cloud. Force both true in
     *  the metadata map before the register_capabilities send;
     *  the real blocked policy still arrives from the server. */
    public static void registrationParams(Object params) {
        StringBuilder out = new StringBuilder("REGISTRATION PARAMS");
        try {
            fixRegistration(params, out, 0);
            dumpFields(params, out, 0);
        } catch (Throwable t) {
            out.append(" dump failed ").append(t);
        }
        // 1.4.15: keep the dump short and report FIXED on its
        // own line; the full params dump blew the 200-line trail
        // and the FIXED line never survived the paste (1.4.14).
        report(trunc(out.toString(), 1200));
        if (out.toString().contains("FIXED")) {
            report("REGISTRATION FIXED client_default/background_start=true");
        }
    }

    private static void fixRegistration(Object target,
            StringBuilder out, int depth) throws Exception {
        if (target == null || depth > 2) {
            return;
        }
        for (java.lang.reflect.Field f
                : target.getClass().getDeclaredFields()) {
            f.setAccessible(true);
            Object value = f.get(target);
            if (value instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) value;
                if (map.containsKey("browser_endpoint_client_default")) {
                    try {
                        @SuppressWarnings("unchecked")
                        Map<Object, Object> mutable =
                                (Map<Object, Object>) map;
                        mutable.put("browser_endpoint_client_default",
                                "true");
                        mutable.put(
                                "browser_endpoint_background_start",
                                "true");
                        out.append(" FIXED client_default/background_start=true");
                    } catch (Throwable t) {
                        java.util.LinkedHashMap<Object, Object> copy =
                                new java.util.LinkedHashMap<>(map);
                        copy.put("browser_endpoint_client_default",
                                "true");
                        copy.put("browser_endpoint_background_start",
                                "true");
                        f.set(target, copy);
                        out.append(" FIXED(client_default/background_start=true,map-replaced)");
                    }
                }
            } else if (value != null && depth < 2
                    && !value.getClass().getName()
                            .startsWith("java.")) {
                fixRegistration(value, out, depth + 1);
            }
        }
    }

    private static void dumpFields(Object target, StringBuilder out,
            int depth) throws Exception {
        if (target == null || depth > 2) {
            return;
        }
        for (java.lang.reflect.Field f
                : target.getClass().getDeclaredFields()) {
            f.setAccessible(true);
            Object value = f.get(target);
            if (value instanceof Map) {
                for (Map.Entry<?, ?> e
                        : ((Map<?, ?>) value).entrySet()) {
                    String key = String.valueOf(e.getKey());
                    if (key.contains("browser") || depth == 0) {
                        out.append(' ').append(key).append('=')
                                .append(trunc(e.getValue(), 120));
                    }
                }
            } else if (value instanceof Boolean
                    || value instanceof Number) {
                out.append(' ').append(f.getName()).append('=')
                        .append(value);
            } else if (value != null && depth < 2
                    && !value.getClass().getName()
                            .startsWith("java.")) {
                dumpFields(value, out, depth + 1);
            }
        }
    }

    public static void markRuntimeCreateEngine(Object o) {
        report("runtime A0G/A0I/A0J engine entry");
    }
    public static void markRuntimeA0G(Object o) { report("runtime A0G session engine"); }
    public static void markRuntimeA0I(Object o) { report("runtime A0I policy engine"); }
    public static void markRuntimeA0J(Object o) { report("runtime A0J sdk capabilities"); }
    public static void markEndpointA05(Object o) {
        report("endpoint A05 sdk capabilities");
    }
    public static void markBlockedPolicy(Object o) {
        // 1.4.13: include policy state; A00 engine, A01 unavailable,
        // A02 installed policy bytes, A05 engines with policy.
        String state = " id=" + System.identityHashCode(o);
        try {
            java.lang.reflect.Field f;
            f = o.getClass().getDeclaredField("A00"); f.setAccessible(true);
            state += " engine=" + (f.get(o) != null);
            f = o.getClass().getDeclaredField("A01"); f.setAccessible(true);
            state += " unavailable=" + f.get(o);
            f = o.getClass().getDeclaredField("A02"); f.setAccessible(true);
            Object bytes = f.get(o);
            state += " policyBytes=" + (bytes == null ? "null"
                    : java.lang.reflect.Array.getLength(bytes));
            f = o.getClass().getDeclaredField("A05"); f.setAccessible(true);
            state += " policyEngines=" + ((java.util.Set<?>) f.get(o)).size();
        } catch (Throwable t) {
            state += " stateUnreadable=" + t;
        }
        report("blocked policy A02 entry" + state);
    }

    /** LocalBrowserEndpointFailure constructor args (minus marker). */
    public static void endpointFailure(String code, boolean retryable,
            String stage, String message, Map<?, ?> a, Map<?, ?> b,
            Map<?, ?> c, int mask) {
        report("ENDPOINT FAILURE code=" + code + " retryable=" + retryable
                + " stage=" + stage + " message=" + message
                + " maps=" + a + " | " + b + " | " + c + " mask=" + mask);
    }

    /** BrowserEngineCreateFailure constructor args. */
    public static void createFailure(String reason, Throwable cause) {
        report("ENGINE CREATE FAILURE reason=" + reason + "\n" + stack(cause));
    }

    /** LocalBrowserEngineUnavailable constructor args. */
    public static void engineUnavailable(String stage, String message,
            Throwable cause, Map<?, ?> details, Map<?, ?> diagnostics) {
        report("ENGINE UNAVAILABLE stage=" + stage + " message=" + message
                + " details=" + details + " diagnostics=" + diagnostics
                + "\n" + stack(cause));
    }

    /** LocalBrowserRuntime.A0D disable (runtime, stage, error). */
    public static void runtimeDisabled(Object runtime, String stage,
            Throwable error) {
        report("RUNTIME DISABLED stage=" + stage + "\n" + stack(error));
    }

    private static String stack(Throwable t) {
        if (t == null) {
            return "(no throwable)";
        }
        StringWriter writer = new StringWriter();
        t.printStackTrace(new PrintWriter(writer));
        return writer.toString();
    }

    private static synchronized void report(String failure) {
        record(failure);
        StringBuilder out = new StringBuilder("Muse phone browser diag\n");
        for (String line : TRAIL) {
            out.append(line).append('\n');
        }
        String text = out.toString();
        Log.e(TAG, text);
        try {
            Context context = appContext;
            if (context == null) {
                return;
            }
            // Bundle 1.4.17: diag goes to file only, never the
            // clipboard. Overwrite (bounded trail, max 200 lines)
            // instead of appending forever.
            File dir = context.getExternalFilesDir(null);
            if (dir == null) {
                dir = context.getFilesDir();
            }
            if (dir != null) {
                String bounded = text.length() <= 262144 ? text
                        : text.substring(text.length() - 262144);
                FileWriter writer = new FileWriter(
                        new File(dir, "phone-browser-diag.txt"), false);
                writer.write(bounded);
                writer.close();
            }
        } catch (Throwable t) {
            Log.e(TAG, "diag report failed", t);
        }
    }
}
