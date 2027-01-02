#!/usr/bin/env python3
"""Static regression guard for phone-browser bundles.

Fails loud if a later edit drops an earlier fix:
1.4.16 engine load returns null, 1.4.17 diag never touches the
clipboard, 1.4.20 desktop marker intercept + button, 1.4.21
foreground recovery, 1.4.22 session persistence (cookie flush,
settle wait, visibility) with no anti-bot evasion in the new
code. Run from repo root; build.sh runs it before every build.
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
    ("1.4.22 no evasion in session code",
     "AutomationControlled" not in session + logic
     and "setUserAgentString" not in session
     and "dispatchTouchEvent" not in session
     and "performClick" not in session),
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
    ("bundle version bumped", "Version: 1.4.23" in build),
]
failed = [name for name, ok in checks if not ok]
for name, ok in checks:
    print(("PASS " if ok else "FAIL ") + name)
if failed:
    print("LOUD: regression check failed:", ", ".join(failed))
    sys.exit(1)
print("all phone-browser regression checks pass")
