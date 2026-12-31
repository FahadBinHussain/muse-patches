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
 * Loud diagnostic capture for the phone-browser dispatch path
 * (bundle 1.4.10). Engine init is proven on device, but browser
 * tasks still register, then get lost to cloud with no visible
 * error: every failure on this path is swallowed into telemetry
 * (LocalBrowserEndpointFailure, BrowserEngineCreateFailure,
 * LocalBrowserEngineUnavailable, Runtime disable). Hooks record
 * each stage entry and, on any failure construction or runtime
 * disable, copy the full stage trail plus the exact failure to
 * the clipboard (same route as Copy crash log) and to
 * phone-browser-diag.txt in the app external files dir. If a task
 * is lost and the clipboard holds no failure, dispatch never
 * reached the endpoint at all.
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

    // Stage entry markers; argument is p0 of the hooked method,
    // unused, present only so the hook needs no free register.
    public static void markDispatch(Object o) { record("dispatch AGJ received"); }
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
