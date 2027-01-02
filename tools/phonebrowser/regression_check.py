#!/usr/bin/env python3
"""Static regression guard for phone-browser bundles.

Fails loud if a later edit drops an earlier fix:
1.4.16 engine load returns null, 1.4.17 diag never touches the
clipboard, 1.4.20 desktop marker intercept + button, 1.4.21
foreground recovery, 1.4.22 session persistence (cookie flush,
settle wait, visibility), 1.4.23 long-background recovery, 1.4.24
real browser identity + Cloudflare challenge flow.

The 1.4.22 "no evasion" rule was removed on purpose (bundle
1.4.24): the browser now reports the Chromium version, Android
release and device model it really runs, and the challenge is
clicked as a real pointer event at the widget's own position. The
rule that still holds is narrower and is checked below: the
challenge must never be solved with a JavaScript-dispatched fake
click, and the user agent must never be invented.
Run from repo root; build.sh runs it before every build.
"""
import pathlib
import sys

root = pathlib.Path(__file__).resolve().parents[2]
pb = root / "tools/phonebrowser/src/luvztroy/muse/phonebrowser"
diag = (pb / "PhoneBrowserDiag.java").read_text()
desktop = (pb / "PhoneBrowserDesktopMode.java").read_text()
session = (pb / "PhoneBrowserSession.java").read_text()
logic = (pb / "PhoneBrowserSessionLogic.java").read_text()
recovery = (pb / "PhoneBrowserRecoveryLogic.java").read_text()
identity = (pb / "PhoneBrowserIdentity.java").read_text()
identity_logic = (pb / "PhoneBrowserIdentityLogic.java").read_text()
challenge = (pb / "PhoneBrowserChallenge.java").read_text()
challenge_logic = (pb / "PhoneBrowserChallengeLogic.java").read_text()
patches = (root / "src/main/kotlin/luvztroy/muse"
           / "MusePatches.kt").read_text()
build = (root / "build.sh").read_text()

checks = [
    ("1.4.16 engine load null return",
     "const/4 v0, 0x0" in patches and "return-object v0" in patches),
    ("1.4.17 diag clipboard-free",
     "ClipboardManager" not in diag and "setPrimaryClip" not in diag),
    ("1.4.20 desktop marker intercept",
     "shouldInterceptRequest" in patches
     and "muse-desktop-mode.invalid" in desktop),
    ("1.4.20 desktop floating button",
     "Desktop: ON" in desktop and "Desktop: OFF" in desktop),
    ("1.4.21 foreground recovery",
     "foregroundRecovery" in diag and "FOREGROUND RECOVERY" in diag),
    ("1.4.22 session cookie flush on page finish",
     "onPageFinished" in patches and "flushCookies" in session
     and "setAcceptThirdPartyCookies" in session),
    ("1.4.22 session settle wait",
     "SETTLE_MS" in logic and "page settled" in session),
    ("1.4.22 session visibility restore",
     "shouldRestoreVisibility" in logic
     and "onVisibilityTick" in session),
    ("tests gate the build",
     "run_tests.sh" in build),
    ("1.4.23 long-background recovery triggers",
     "process-start" in recovery
     and "foreground-return" in recovery
     and "scheduleRecovery" in diag),
    ("1.4.23 recovery retries until send observed",
     "shouldRetry" in recovery and "sentObserved" in diag
     and "lastRegistrationSendAtMs" in diag),
    ("1.4.23 strong instance references",
     "new WeakReference" not in diag
     and "resolveInstances" in diag),
    # 1.4.24: the identity the browser reports.
    ("1.4.24 identity comes from the live client hints",
     "fullVersionFromMetadata" in identity_logic
     and "getUserAgentMetadataMap" in identity),
    ("1.4.24 identity falls back to the webview provider package",
     "webview provider package" in identity
     and "webViewPackageVersion" in identity),
    ("1.4.24 identity uses the real device facts",
     "Build.VERSION.RELEASE" in identity
     and "Build.MODEL" in identity),
    ("1.4.24 the user agent is never invented",
     "chromeMajor <= 0" in identity_logic
     and "buildMobileUserAgent" in identity_logic
     and "buildDesktopUserAgent" in identity_logic),
    ("1.4.24 webview markers are removed",
     "Version/4.0" in identity_logic
     and "stripWebViewMarkers" in identity_logic),
    ("1.4.24 the desktop mode uses the new identity",
     "PhoneBrowserIdentity.applyMobile" in desktop
     and "PhoneBrowserIdentity.applyDesktop" in desktop),
    # 1.4.24: the challenge flow.
    ("1.4.24 the challenge settles before it acts",
     "SETTLE_MS = 12000L" in challenge_logic),
    ("1.4.24 the challenge is clicked with a real pointer event",
     "MotionEvent" in challenge
     and "dispatchTouchEvent" in challenge
     and "ACTION_DOWN" in challenge),
    ("1.4.24 the challenge never uses a javascript fake click",
     "element.click(" not in challenge
     and "dispatchEvent(" not in challenge
     and "new MouseEvent" not in challenge
     and "new PointerEvent" not in challenge),
    ("1.4.24 the target url is loaded again after the challenge",
     "loadUrl(url)" in challenge
     and "MAX_RENAVIGATIONS" in challenge_logic),
    ("1.4.24 a challenge that survives is reported as a failure",
     "ACTION_STOP_FAILED" in challenge_logic
     and "real refusal" in challenge),
    ("1.4.24 cf_clearance is read but its value is never logged",
     "cf_clearance" in challenge_logic
     and "clearanceCookieLength" in challenge
     and "cf_clearance=" not in challenge),
    ("1.4.24 the challenge trail reaches the diag file",
     "public static void challenge(" in diag
     and "PhoneBrowserChallenge.onPageFinished" in session),
    ("1.4.24 the browser has to be visible for the challenge",
     "ensureVisible" in challenge
     and "hidden tab" in challenge),
    ("bundle version bumped", "Version: 1.4.24" in build),
]
failed = [name for name, ok in checks if not ok]
for name, ok in checks:
    print(("PASS " if ok else "FAIL ") + name)
if failed:
    print("LOUD: regression check failed:", ", ".join(failed))
    sys.exit(1)
print("all phone-browser regression checks pass")
