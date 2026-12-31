package luvztroy.muse.phonebrowser;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.util.Log;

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
 * Loud diagnostic capture for the phone-browser path (bundles
 * 1.4.10-1.4.11). Engine init is proven on device, but browser
 * tasks still register, then get lost to cloud with no visible
 * error: every failure on this path is swallowed into telemetry
 * (LocalBrowserEndpointFailure, BrowserEngineCreateFailure,
 * LocalBrowserEngineUnavailable, Runtime disable). 1.4.10 hooks
 * recorded dispatch-stage entries and copied the trail to the
 * clipboard only on failure construction; on device a lost task
 * left the clipboard empty, which proves only that no failure
 * constructor fired, not where the task stopped. 1.4.11 therefore
 * also copies the full timestamped trail to the clipboard at each
 * earlier stage: connection state change, registration build and
 * send, local-browser eligibility telemetry (result/reason map),
 * client.invoke frame arrival, dispatcher entry and endpoint
 * handler AGJ entry. The last clipboard snapshot after a lost
 * task names the furthest stage the task actually reached.
 * Trail also appends to phone-browser-diag.txt in the app
 * external files dir.
 */
public final class PhoneBrowserDiag {
    private static final String TAG = "MusePhoneBrowser";
    private static final ArrayDeque<String> TRAIL = new ArrayDeque<>();
    private static Context appContext;

    private PhoneBrowserDiag() {
    }

    public static void attach(Context context) {
        try {
            appContext = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
        } catch (Throwable ignored) {
        }
        record("diag attached");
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

    // Earlier-stage markers (bundle 1.4.11): each copies the full
    // trail to the clipboard, so a lost task leaves a snapshot of
    // the furthest stage reached instead of an empty clipboard.

    /** HatchNodeClient.A08 registration snapshot build/send entry. */
    public static void markRegistrationBuild(Object o) {
        report("REGISTRATION build entry (NodeClient A08)");
    }

    /** HatchClientCapabilitiesProtocol.A02 register_capabilities send. */
    public static void markRegistrationSend(Object o) {
        report("REGISTRATION send entry (protocol A02)");
    }

    /** HatchNodeClient.A09 register loop entry; trail only. */
    public static void markRegisterLoop(Object o) {
        record("register loop entry (NodeClient A09)");
    }

    /** LocalBrowserRuntime.A08 reregister request entry. */
    public static void markReregister(Object o) {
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
     * for registration; copy it to the clipboard. Other
     * local-browser events go to the trail only.
     */
    public static void telemetry(Object sink, Long when, String event,
            String sub, Map<?, ?> map) {
        if (event == null || !event.contains("local_browser")) {
            return;
        }
        // 1.4.12: every local-browser telemetry event copies the
        // trail; command_failure / engine_load maps carry the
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
     * params. Browser commands copy the trail to the clipboard;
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
     * copy the exact stack to the clipboard.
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
    public static void markRuntimePrepare(Object o) { record("runtime A04 engine prepare"); }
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
            ClipboardManager clipboard = (ClipboardManager)
                    context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(
                        ClipData.newPlainText("Muse phone browser diag", text));
            }
            File dir = context.getExternalFilesDir(null);
            if (dir != null) {
                FileWriter writer = new FileWriter(
                        new File(dir, "phone-browser-diag.txt"), true);
                writer.write(text);
                writer.write("\n---\n");
                writer.close();
            }
        } catch (Throwable t) {
            Log.e(TAG, "diag report failed", t);
        }
    }
}
