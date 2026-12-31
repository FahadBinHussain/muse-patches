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
        if (event.contains("eligibility")) {
            report("ELIGIBILITY " + event + "/" + sub + " " + map);
        } else {
            record("telemetry " + event + "/" + sub + " " + map);
        }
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
    public static void markEndpointA02(Object o) { record("endpoint A02"); }
    public static void markEndpointA03(Object o) { record("endpoint A03"); }
    public static void markEndpointA04(Object o) { record("endpoint A04"); }
    public static void markEndpointA0A(Object o) { record("endpoint A0A"); }
    public static void markEndpointA0F(Object o) { record("endpoint A0F stale-check"); }
    public static void markRuntimeSession(Object o) { record("runtime A01 session create"); }
    public static void markRuntimeLoad(Object o) { record("runtime A03 engine load"); }
    public static void markRuntimePrepare(Object o) { record("runtime A04 engine prepare"); }
    public static void markRuntimeCreate(Object o) { record("runtime A05 engine create"); }
    public static void markConnectionPrepare(Object o) { record("connection A0F prepare"); }
    public static void markConnectionA03(Object o) { record("connection A03"); }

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
