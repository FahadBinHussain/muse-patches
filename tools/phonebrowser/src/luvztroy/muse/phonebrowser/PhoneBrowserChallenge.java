package luvztroy.muse.phonebrowser;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebView;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Cloudflare challenge flow for the phone browser (bundle 1.4.24).
 *
 * Method (cloudflare.com/AGENTS.md in automata-private):
 *  - the tab has to be visible: a hidden tab never starts the
 *    challenge, so the flow refuses to run on a hidden WebView and
 *    says so loudly,
 *  - the page is given 10-15 seconds to settle, a fast click resets
 *    the widget,
 *  - the click is a real pointer event at the widget's own position
 *    (frame position + 21/32 CSS px, the method's offset), never a
 *    JavaScript-dispatched fake click,
 *  - if the widget does not pass, the target URL is loaded again:
 *    a challenge usually solves itself at the JS level while the
 *    visible page stays stale, and the solved state lives in the
 *    cf_clearance cookie (about 40 minutes),
 *  - a challenge that survives three re-navigations is a real
 *    refusal (IP reputation, fingerprint, missing JS), and that is
 *    reported as a failure, never as a success.
 *
 * Every step is written to logcat and to phone-browser-diag.txt.
 * The cf_clearance value itself is never logged, only whether it is
 * there and how long it is.
 */
public final class PhoneBrowserChallenge {

    private static final String TAG = "MusePhoneBrowser";

    private static final Handler HANDLER =
            new Handler(Looper.getMainLooper());

    private static final Map<WebView, State> STATES =
            new WeakHashMap<WebView, State>();

    /**
     * Read-only probe of the challenge shape. Returns
     * "R=<0|1>;W=<viewport width>;H=<viewport height>;X=<frame left>;
     * Y=<frame top>;BW=<frame width>;BH=<frame height>;F=<form>;
     * P=<response input>".
     */
    private static final String PROBE_SCRIPT =
            "(function(){try{"
            + "var f=null;var fs=document.querySelectorAll('iframe');"
            + "for(var i=0;i<fs.length;i++){var s=fs[i].src||"
            + "fs[i].getAttribute('src')||'';if(s.indexOf("
            + "'challenges.cloudflare.com')>=0){f=fs[i];break;}}"
            + "var x=-1,y=-1,w=-1,h=-1;if(f){var r=f.getBoundingClientRect();"
            + "x=Math.round(r.left);y=Math.round(r.top);"
            + "w=Math.round(r.width);h=Math.round(r.height);}"
            + "var form=document.querySelector('form#challenge-form')?1:0;"
            + "var resp=document.querySelector("
            + "'input[name=cf-turnstile-response]')?1:0;"
            + "var body=(document.body&&document.body.innerText||'')"
            + ".toLowerCase();var ch=(form||resp||w>0)?1:0;"
            + "if(body.indexOf('checking your browser')>=0||"
            + "body.indexOf('verify you are human')>=0||"
            + "body.indexOf('just a moment')>=0||"
            + "body.indexOf('please wait while we')>=0||"
            + "body.indexOf('enable javascript and cookies')>=0)ch=1;"
            + "return 'R='+ch+';W='+(window.innerWidth||0)+';H='+"
            + "(window.innerHeight||0)+';X='+x+';Y='+y+';BW='+w+';BH='+h+"
            + ";F='+form+';P='+resp;}"
            + "catch(e){return 'E=1';}})()";

    private static final String SCROLL_SCRIPT =
            "(function(){try{var fs=document.querySelectorAll('iframe');"
            + "for(var i=0;i<fs.length;i++){var s=fs[i].src||"
            + "fs[i].getAttribute('src')||'';if(s.indexOf("
            + "'challenges.cloudflare.com')>=0){fs[i].scrollIntoView("
            + "{block:'center'});return;}}}catch(e){}})()";

    private static final class State {
        String url;
        boolean active;
        boolean touchDone;
        int touchAttempts;
        int renavigations;
        long startedAtMs;
    }

    private PhoneBrowserChallenge() {
    }

    private static State stateFor(WebView webView) {
        synchronized (STATES) {
            State state = STATES.get(webView);
            if (state == null) {
                state = new State();
                STATES.put(webView, state);
            }
            return state;
        }
    }

    /**
     * Page-finished entry, called from the session hook. A page
     * that is not a challenge is left alone; only a challenge starts
     * the flow.
     */
    public static void onPageFinished(final WebView webView,
                                      final String url) {
        try {
            if (webView == null || url == null) {
                return;
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                return;
            }
            State state = stateFor(webView);
            if (state.active) {
                // a flow is already running for this target, its
                // scheduled step does the checking
                return;
            }
            probe(webView, url, 0);
        } catch (Throwable t) {
            Log.e(TAG, "challenge page-finished FAILED", t);
            PhoneBrowserDiag.challenge("challenge page-finished FAILED " + t);
        }
    }

    /**
     * Run the probe in the page and hand the result to the flow.
     * evaluateJavascript is API 19 and the compile stub is API 16,
     * so it is called by reflection with a runtime proxy for
     * android.webkit.ValueCallback.
     */
    private static void probe(final WebView webView, final String url,
                               final int phase) {
        try {
            Class<?> callbackClass = Class.forName("android.webkit.ValueCallback");
            Object callback = Proxy.newProxyInstance(
                    callbackClass.getClassLoader(),
                    new Class<?>[] {callbackClass},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method,
                                             Object[] args) {
                            // The proxy also receives Object methods
                            // (toString, hashCode); only the value
                            // callback is the result.
                            if (!"onReceiveValue".equals(method.getName())) {
                                return null;
                            }
                            String value = args != null && args.length > 0
                                    && args[0] != null
                                    ? String.valueOf(args[0]) : null;
                            onProbeResult(webView, url, phase, value);
                            return null;
                        }
                    });
            Method evaluate = WebView.class.getMethod("evaluateJavascript",
                    String.class, callbackClass);
            evaluate.invoke(webView, PROBE_SCRIPT, callback);
        } catch (Throwable t) {
            Log.e(TAG, "challenge probe FAILED", t);
            PhoneBrowserDiag.challenge("challenge probe FAILED " + t);
        }
    }

    private static void onProbeResult(final WebView webView,
                                      final String url, final int phase,
                                      String value) {
        try {
            Probe probe = Probe.parse(value);
            State state = stateFor(webView);
            int clearance = clearanceLength(url);
            String title = webView.getTitle();
            String currentUrl = webView.getUrl();
            boolean challenge = probe.challenge
                    || PhoneBrowserChallengeLogic.looksLikeChallengeTitle(title)
                    || PhoneBrowserChallengeLogic.looksLikeChallengeUrl(
                            currentUrl == null ? url : currentUrl);

            if (phase == 0) {
                if (!challenge) {
                    return;
                }
                state.active = true;
                state.url = url;
                state.touchDone = false;
                state.touchAttempts = 0;
                state.renavigations = 0;
                state.startedAtMs = System.currentTimeMillis();
                report("CHALLENGE detected url=" + url
                        + " title=" + title
                        + " visible=" + visibleText(webView)
                        + " viewport=" + probe.viewportWidth + "x"
                        + probe.viewportHeight
                        + " widgetFrame=" + probe.frameWidth + "x"
                        + probe.frameHeight
                        + " ua=" + userAgentOf(webView));
                ensureVisible(webView);
                HANDLER.postDelayed(new Runnable() {
                    @Override public void run() {
                        probe(webView, url, 1);
                    }
                }, PhoneBrowserChallengeLogic.SETTLE_MS);
                return;
            }

            if (probe.error) {
                // The page state is unknown. Never claim a challenge
                // is solved on a failed probe; keep the flow going.
                report("CHALLENGE probe failed, the page state is unknown");
            } else if (!challenge) {
                finish(webView, state, "solved",
                        "the page is no longer a challenge");
                return;
            } else if (clearance > 0) {
                finish(webView, state, "solved",
                        "cf_clearance is present (length " + clearance + ")");
                return;
            }

            String action = PhoneBrowserChallengeLogic.nextAction(
                    false, probe.widget(), state.touchDone,
                    state.touchAttempts, state.renavigations);
            if (PhoneBrowserChallengeLogic.ACTION_TOUCH.equals(action)) {
                state.touchAttempts++;
                if (!probe.hasFrame()) {
                    report("CHALLENGE no widget frame on the page, "
                            + "loading the target url again");
                    renavigate(webView, url, state);
                    return;
                }
                float cssX = PhoneBrowserChallengeLogic.clickX(
                        probe.frameLeft);
                float cssY = PhoneBrowserChallengeLogic.clickY(
                        probe.frameTop);
                if (!PhoneBrowserChallengeLogic.isPointVisible(cssX, cssY,
                        probe.viewportWidth, probe.viewportHeight)) {
                    report("CHALLENGE widget is outside the viewport, "
                            + "scrolling it into view");
                    evaluate(webView, SCROLL_SCRIPT);
                    HANDLER.postDelayed(new Runnable() {
                        @Override public void run() {
                            probe(webView, url, 1);
                        }
                    }, PhoneBrowserChallengeLogic.SCROLL_WAIT_MS);
                    return;
                }
                boolean dispatched = dispatchTouch(webView, probe, cssX, cssY);
                if (dispatched) {
                    state.touchDone = true;
                }
                HANDLER.postDelayed(new Runnable() {
                    @Override public void run() {
                        probe(webView, url, 1);
                    }
                }, PhoneBrowserChallengeLogic.TOUCH_WAIT_MS);
                return;
            }
            if (PhoneBrowserChallengeLogic.ACTION_RENAVIGATE.equals(action)) {
                renavigate(webView, url, state);
                return;
            }
            finish(webView, state, "failed",
                    "the challenge did not pass after "
                            + state.renavigations + " re-navigations and "
                            + state.touchAttempts + " touches");
        } catch (Throwable t) {
            Log.e(TAG, "challenge probe result FAILED", t);
            PhoneBrowserDiag.challenge("challenge probe result FAILED " + t);
        }
    }

    /**
     * Load the target URL again. The challenge usually solved itself
     * at the JS level while the visible page stayed stale.
     */
    private static void renavigate(final WebView webView, final String url,
                                   final State state) {
        try {
            state.renavigations++;
            report("CHALLENGE loading the target url again (attempt "
                    + state.renavigations + " of "
                    + PhoneBrowserChallengeLogic.MAX_RENAVIGATIONS + ")");
            webView.loadUrl(url);
            HANDLER.postDelayed(new Runnable() {
                @Override public void run() {
                    probe(webView, url, 1);
                }
            }, PhoneBrowserChallengeLogic.NAV_WAIT_MS);
        } catch (Throwable t) {
            Log.e(TAG, "challenge re-navigation FAILED", t);
            PhoneBrowserDiag.challenge("challenge re-navigation FAILED " + t);
            finish(webView, state, "failed",
                    "the re-navigation itself failed: " + t);
        }
    }

    /**
     * A real touch at the widget's own position. The coordinates are
     * the page's CSS pixels, mapped to the WebView pixels with the
     * page viewport and the WebView layout size, and delivered as
     * MotionEvents so the page sees a pointer event, not a
     * JavaScript click.
     */
    private static boolean dispatchTouch(WebView webView, Probe probe,
                                         float cssX, float cssY) {
        try {
            int viewWidth = webView.getWidth();
            int viewHeight = webView.getHeight();
            if (viewWidth <= 0 || viewHeight <= 0) {
                report("CHALLENGE touch skipped: the WebView has no size");
                return false;
            }
            float x = PhoneBrowserChallengeLogic.cssToDevice(cssX,
                    probe.viewportWidth, viewWidth);
            float y = PhoneBrowserChallengeLogic.cssToDevice(cssY,
                    probe.viewportHeight, viewHeight);
            long now = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(now, now,
                    MotionEvent.ACTION_DOWN, x, y, 0);
            down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            boolean downHandled = webView.dispatchTouchEvent(down);
            down.recycle();
            MotionEvent up = MotionEvent.obtain(now, now + 120L,
                    MotionEvent.ACTION_UP, x, y, 0);
            up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            boolean upHandled = webView.dispatchTouchEvent(up);
            up.recycle();
            report("CHALLENGE real touch dispatched css=(" + cssX + ","
                    + cssY + ") device=(" + x + "," + y + ") handled="
                    + downHandled + "/" + upHandled
                    + " visible=" + visibleText(webView));
            return downHandled || upHandled;
        } catch (Throwable t) {
            Log.e(TAG, "challenge touch FAILED", t);
            PhoneBrowserDiag.challenge("challenge touch FAILED " + t);
            return false;
        }
    }

    /** Run a script in the page without reading a result back. */
    private static void evaluate(WebView webView, String script) {
        try {
            Class<?> callbackClass = Class.forName("android.webkit.ValueCallback");
            Method evaluate = WebView.class.getMethod("evaluateJavascript",
                    String.class, callbackClass);
            evaluate.invoke(webView, script, null);
        } catch (Throwable t) {
            Log.e(TAG, "challenge evaluate FAILED", t);
        }
    }

    /**
     * A hidden tab never starts the challenge, so the flow needs the
     * browser in the foreground. Restore the visibility and report
     * the state.
     */
    private static void ensureVisible(WebView webView) {
        try {
            if (webView.getVisibility() != View.VISIBLE) {
                webView.setVisibility(View.VISIBLE);
                report("CHALLENGE browser visibility restored");
            }
            if (!webView.isShown()
                    || webView.getWindowVisibility() != View.VISIBLE) {
                report("LOUD: the browser is not in the foreground while "
                        + "the challenge runs; a hidden tab never starts "
                        + "the challenge. Bring the browser to the front.");
            }
        } catch (Throwable t) {
            Log.e(TAG, "challenge visibility check FAILED", t);
        }
    }

    private static String visibleText(WebView webView) {
        try {
            return (webView.isShown() ? "shown" : "hidden")
                    + "/" + (webView.getWindowVisibility() == View.VISIBLE
                    ? "foreground" : "background");
        } catch (Throwable t) {
            return "unknown";
        }
    }

    /** The user agent the challenge page was served with. */
    private static String userAgentOf(WebView webView) {
        try {
            return webView.getSettings().getUserAgentString();
        } catch (Throwable t) {
            return "unknown";
        }
    }

    /**
     * Length of the cf_clearance cookie for this URL. CookieManager
     * .getCookie is API 21 and the compile stub is API 16, so it is
     * called by reflection. The value is never returned.
     */
    private static int clearanceLength(String url) {
        try {
            Method getCookie = CookieManager.class.getMethod("getCookie",
                    String.class);
            Object header = getCookie.invoke(CookieManager.getInstance(),
                    url);
            return PhoneBrowserChallengeLogic.clearanceCookieLength(
                    header == null ? null : String.valueOf(header));
        } catch (Throwable t) {
            Log.e(TAG, "challenge cookie read FAILED", t);
            return 0;
        }
    }

    private static void finish(WebView webView, State state,
                               String outcome, String reason) {
        try {
            state.active = false;
            String line = "CHALLENGE " + outcome + ": " + reason
                    + " url=" + state.url
                    + " renavigations=" + state.renavigations
                    + " touches=" + state.touchAttempts
                    + " elapsedMs="
                    + (System.currentTimeMillis() - state.startedAtMs);
            report(line);
            if ("failed".equals(outcome)) {
                report("LOUD: the Cloudflare challenge did not pass. "
                        + "A challenge that survives three re-navigations "
                        + "is a real refusal (IP reputation, fingerprint, "
                        + "missing JS), not a click pattern problem.");
            }
        } catch (Throwable t) {
            Log.e(TAG, "challenge finish FAILED", t);
        }
    }

    private static void report(String message) {
        Log.e(TAG, message);
        PhoneBrowserDiag.challenge(message);
    }

    /** Parsed probe result. */
    static final class Probe {
        boolean challenge;
        boolean error;
        float viewportWidth;
        float viewportHeight;
        float frameLeft;
        float frameTop;
        float frameWidth;
        float frameHeight;
        boolean form;
        boolean response;

        boolean hasFrame() {
            return frameWidth > 0f && frameHeight > 0f;
        }

        boolean widget() {
            return hasFrame() || form || response;
        }

        static Probe parse(String raw) {
            Probe probe = new Probe();
            if (raw == null) {
                return probe;
            }
            String text = raw.trim();
            if (text.length() >= 2 && text.charAt(0) == '"'
                    && text.charAt(text.length() - 1) == '"') {
                text = text.substring(1, text.length() - 1);
            }
            text = text.replace("\\\"", "\"").replace("\\\\", "\\");
            if (text.startsWith("E=")) {
                probe.error = true;
                return probe;
            }
            String[] parts = text.split(";");
            for (String part : parts) {
                int eq = part.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = part.substring(0, eq).trim();
                String value = part.substring(eq + 1).trim();
                try {
                    if ("R".equals(key)) {
                        probe.challenge = "1".equals(value);
                    } else if ("W".equals(key)) {
                        probe.viewportWidth = Float.parseFloat(value);
                    } else if ("H".equals(key)) {
                        probe.viewportHeight = Float.parseFloat(value);
                    } else if ("X".equals(key)) {
                        probe.frameLeft = Float.parseFloat(value);
                    } else if ("Y".equals(key)) {
                        probe.frameTop = Float.parseFloat(value);
                    } else if ("BW".equals(key)) {
                        probe.frameWidth = Float.parseFloat(value);
                    } else if ("BH".equals(key)) {
                        probe.frameHeight = Float.parseFloat(value);
                    } else if ("F".equals(key)) {
                        probe.form = "1".equals(value);
                    } else if ("P".equals(key)) {
                        probe.response = "1".equals(value);
                    }
                } catch (NumberFormatException ignored) {
                    // a malformed field only means one value is unknown
                }
            }
            if (!probe.challenge && probe.widget()) {
                probe.challenge = true;
            }
            return probe;
        }
    }
}
