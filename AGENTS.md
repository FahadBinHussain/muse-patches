# muse-patches notes

- settings row detection (fixed 1.4.3, verified on real patched
  21.0.0.28.138 in ci emulator, run 52527134167): do not walk
  `decor.createAccessibilityNodeInfo()` children from inside the app.
  that node is unsealed, `getChildCount()`/`getChild()` throw
  "cannot perform this action on a not sealed instance", and every
  row check dies before detection. compose semantics text is read by
  enumerating virtual view ids on each view's
  `AccessibilityNodeProvider` (`createAccessibilityNodeInfo(vid)` for
  vid 0..799); each returned node's own text/contentDescription are
  readable without child traversal.
  `findAccessibilityNodeInfosByText` probing and semantics-owner
  reflection both returned no usable labels on .28, do not retry them
  as the primary route.
- real-app proof route: `.github/workflows/emulator-test.yml` +
  `tools/emulator_test.sh` build the bundle, patch the stock apk with
  auto-accept + copy crash log only, run it on a google_apis api 35
  emulator (arm translation required, the apk is arm64-only; aosp
  target fails install with INSTALL_FAILED_NO_MATCHING_ABIS), open
  settings via the gear, and upload screenshots/hierarchy/logcat.
  the stock apk fixture comes from the private draft release
  `ci-apk-21-0-0-28`; re-upload it there before a manual run if it
  was cleaned up. harness/robolectric screenshots are not proof.
