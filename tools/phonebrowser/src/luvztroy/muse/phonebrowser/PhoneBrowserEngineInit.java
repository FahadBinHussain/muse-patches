package luvztroy.muse.phonebrowser;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.lang.reflect.Field;

/**
 * Early, deterministic phone-browser engine init for patched builds.
 *
 * Stock flow (dex-verified, Muse 21.0.0.28.138): the Voltron load task
 * registers the browser_engine split with SoLoader, then engine create
 * (LX/CJz) resolves the .so path through SoLoader sources, sets the
 * UniFFI libraryOverride properties, marks LX/8jO.A01 initialized and
 * touches UniffiLib (JNA Native.register + checksum/vtable init).
 * On patched builds the Voltron load is bypassed (split packaging is
 * REMOTE, LOAD_ONLY refuses it), so that registration never happens and
 * browser tasks register as available, then get lost to cloud.
 *
 * This helper does the same steps directly from nativeLibraryDir,
 * where the bundled .so is extracted (extractNativeLibs=true), at
 * application attach time, and marks LX/8jO.A01 so engine create skips
 * its SoLoader path resolution. Every step logs loudly under
 * MusePhoneBrowser; failure is logged with the exact exception and
 * leaves the stock engine-create path untouched.
 */
public final class PhoneBrowserEngineInit {
    private static final String TAG = "MusePhoneBrowser";
    private static boolean started;

    private PhoneBrowserEngineInit() {
    }

    public static synchronized void install(final Context context) {
        if (started) {
            return;
        }
        started = true;
        PhoneBrowserDiag.attach(context);
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        new Thread(new Runnable() {
            @Override
            public void run() {
                init(app);
            }
        }, "muse-phone-browser-init").start();
    }

    private static void init(Context context) {
        try {
            String nativeDir = context.getApplicationInfo().nativeLibraryDir;
            File engine = new File(nativeDir, "libhatch_browser_core_uniffi.so");
            Log.e(TAG, "engine init start nativeDir=" + nativeDir
                    + " engineFile=" + engine.getAbsolutePath()
                    + " exists=" + engine.isFile() + " length=" + engine.length());
            if (!engine.isFile()) {
                throw new IllegalStateException(
                        "bundled engine .so missing from nativeLibraryDir: " + engine);
            }
            // JNA dispatch first, mirroring LX/8jO.A00 in stock code.
            try {
                System.loadLibrary("jnidispatch");
                Log.e(TAG, "jnidispatch loadLibrary ok");
            } catch (Throwable t) {
                Log.e(TAG, "jnidispatch loadLibrary failed, continuing to "
                        + "boot path property", t);
            }
            System.setProperty("jna.boot.library.path", nativeDir);
            System.load(engine.getAbsolutePath());
            Log.e(TAG, "engine System.load ok");
            System.setProperty(
                    "uniffi.component.hatch_browser_core_uniffi.libraryOverride",
                    engine.getAbsolutePath());
            System.setProperty(
                    "uniffi.component.hatch_browser_protocol.libraryOverride",
                    engine.getAbsolutePath());
            // Touching UniffiLib runs its clinit: JNA Native.register
            // with the override path, contract/checksum verification
            // and callback vtable registration.
            Class<?> uniffiLib = Class.forName(
                    "com.hatch.browser.core.UniffiLib", true,
                    PhoneBrowserEngineInit.class.getClassLoader());
            Log.e(TAG, "UniffiLib initialized: " + uniffiLib.getName());
            Class<?> protocolLib = Class.forName(
                    "com.hatch.browser.protocol.UniffiLib", true,
                    PhoneBrowserEngineInit.class.getClassLoader());
            Log.e(TAG, "protocol UniffiLib initialized: " + protocolLib.getName());
            // Mark stock engine-create library init as done (LX/8jO.A01)
            // so LX/CJz skips SoLoader path resolution, which has no
            // registered browser_engine split source on patched builds.
            Class<?> initState = Class.forName("X.8jO", true,
                    PhoneBrowserEngineInit.class.getClassLoader());
            Field initialized = initState.getDeclaredField("A01");
            initialized.setAccessible(true);
            initialized.setBoolean(null, true);
            Log.e(TAG, "engine init SUCCESS, LX/8jO.A01=true");
            PhoneBrowserDiag.record("engine init SUCCESS");
        } catch (Throwable t) {
            Log.e(TAG, "engine init FAILED", t);
            PhoneBrowserDiag.record("engine init FAILED " + t);
        }
    }
}
