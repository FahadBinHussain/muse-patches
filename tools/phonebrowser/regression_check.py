#!/usr/bin/env python3
"""Static regression guard for phone-browser bundles.

Fails loud if a later edit drops an earlier fix:
1.4.16 engine load returns null, 1.4.17 diag never touches the
clipboard, 1.4.20 desktop marker intercept + button, 1.4.21
foreground recovery. Run from repo root.
"""
import pathlib
import sys

root = pathlib.Path(__file__).resolve().parents[2]
diag = (root / "tools/phonebrowser/src/luvztroy/muse/phonebrowser"
        / "PhoneBrowserDiag.java").read_text()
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
     and "muse-desktop-mode.invalid" in
     (root / "tools/phonebrowser/src/luvztroy/muse/phonebrowser"
      / "PhoneBrowserDesktopMode.java").read_text()),
    ("1.4.21 foreground recovery",
     "foregroundRecovery" in diag and "FOREGROUND RECOVERY" in diag),
    ("bundle version bumped", "Version: 1.4.21" in build),
]
failed = [name for name, ok in checks if not ok]
for name, ok in checks:
    print(("PASS " if ok else "FAIL ") + name)
if failed:
    print("LOUD: regression check failed:", ", ".join(failed))
    sys.exit(1)
print("all phone-browser regression checks pass")
