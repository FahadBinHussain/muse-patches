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
- phone browser engine (bundle 1.4.4, muse 21.0.0.28.138 only): the
  local-browser native engine is a downloadable Voltron split
  (browser_engine, libhatch_browser_core_uniffi.so); Play SplitInstall
  refuses deferred installs on patched/sideloaded builds, so the phone
  browser never registers (engine_not_installed). the patch bundles
  the .so into lib/arm64-v8a/, declares browser_engine built_in in
  assets/app_modules.json, adds assets/browser_engine/libs.txt (the
  built-in loader only opens it, contents not parsed on that path),
  and makes LX/9Yf;->A01(String)Z return true for "browser_engine"
  (split-present check; obfuscated name, exact-build guarded).
  .so source: universal 21.0.0.28.138 variant (131.69 MB, sha256
  8f4371a5...), .so sha256 d5a7e542... verified against
  assets/app_modules/contents/browser_engine.json in the base apk.
- constructor hooks: never pass `this` to a helper at instruction 0 of
  a `<init>`; it is uninitialized until the super constructor call and
  ART rejects the class (VerifyError, Uninitialized This). the v21
  auto-approve hook in HatchAgentPermissionsRepository.<init> crashed
  bundle 1.4.4 on device this way (the logged-out emulator never
  constructed the repository, so CI proof missed it); install before
  the final return-void instead (fixed 1.4.5).
- bundled native libs: stock manifest is extractNativeLibs=false with
  stored/aligned .so files; a patcher-written deflated .so under lib/
  fails install on API 35 (INSTALL_FAILED_INVALID_APK, failed to
  extract native libraries) even though Android 13 installed it. the
  phone-browser patch sets extractNativeLibs=true (1.4.6); emulator
  install.txt is the proof to check, a green workflow alone is not
  (the test script does not fail on install failure).
- built-in Voltron native libs (bundle 1.4.7): declaring a module
  built_in + libs.txt is not enough. SoLoader
  registerApplicationSplit (LX/9Zn;->A03) registers an
  ExtractFromApkSoSource matching
  ^assets/<module>/([^/]+)/([^/]+\.so)$ and skips the lib/ scan for
  base.apk, so the engine .so must also be at
  assets/browser_engine/arm64-v8a/. with only lib/ (1.4.6) the phone
  browser registered as available but every task was lost to cloud.
- Voltron metadata (bundle 1.4.8): never remove a module from
  downloadable in app_modules.json. LX/9YV;->A05 requires a
  downloadable entry for every module whose hardcoded type
  LX/9VN;->A01 is DOWNLOADABLE (all known modules), else metadata
  load fails for all modules and LX/9YX;->A00 LOAD_ONLY completes
  with error without loading. Declaring built_in alone does not
  make packaging LOCAL either: no split file means REMOTE,
  LOAD_ONLY refuses REMOTE, and LX/9Xw;->A03 throws
  VoltronModuleNotFound before its built-in libs.txt path. The
  phone-browser patch therefore keeps downloadable + built_in and
  bypasses the Voltron load task in
  LocalBrowserEngineModule.A02 (early Unit return); UniFFI JNA
  preloads the bundled lib/ .so via System.loadLibrary from
  nativeLibraryDir (extractNativeLibs=true).
- engine init (bundle 1.4.9): bypassing the Voltron load also skips
  registerApplicationSplit, so SoLoader has no browser_engine split
  source when engine create (LX/CJz) resolves the .so path through
  SoLoader sources and sets UniFFI libraryOverride; tasks register
  then get lost to cloud (1.4.8 on device). the patch installs
  PhoneBrowserEngineInit at application attach: load bundled .so from
  nativeLibraryDir, set libraryOverride properties, initialize
  UniffiLib (JNA register + checksums), mark LX/8jO.A01 so CJz skips
  SoLoader path resolution. logs MusePhoneBrowser, emulator proof
  greps engine init SUCCESS and fails loud without it.
- dispatch diag (bundle 1.4.10): engine init proven on device
  (1.4.9) yet tasks still register then get lost to cloud. every
  failure on the dispatch path is swallowed into telemetry:
  LocalBrowserEndpointFailure (code/stage/message/maps),
  BrowserEngineCreateFailure (reason+cause),
  LocalBrowserEngineUnavailable (stage+details), and
  LocalBrowserRuntime.A0D disables the runtime with only a
  telemetry event. the patch hooks stage entries (handler AGJ,
  endpoint A02/A03/A04/A0A/A0F, runtime A01/A03/A04/A05,
  connection A03/A0F) and those failure constructors + A0D,
  copying the stage trail + exact failure to clipboard and
  phone-browser-diag.txt (PhoneBrowserDiag). constructor hooks
  pass p1.. only, never uninitialized this. if a lost task leaves
  no clipboard failure, dispatch never reached the endpoint.
- earlier-stage diag (bundle 1.4.11): 1.4.10 on device lost the
  task with an empty clipboard, which proves only that no failure
  constructor fired (stage markers were trail-only, never copied).
  Registration chain dex-verified: gateway connection state
  (LX/7Q3 emit; X.6b3 connected sets dispatcher owner job +
  generation and starts registration, X.6b4/X.6b1 clears owner)
  -> HatchNodeClient.A08 snapshot build (LX/7VY local-browser
  case: eligibility reason experiment_disabled/user_disabled/
  runtime_disabled/profile_unsupported/engine_unavailable/
  engine_not_installed via LocalBrowserTelemetry.A05
  local_browser_eligibility; ineligible skips browser_endpoint_*
  metadata; unchanged snapshot not re-sent) -> protocol A02
  client.register_capabilities -> client.invoke frame
  HatchNodeClient.A0I (handler lookup over dispatcher lazy list
  [LocalBrowserNodeHandler, LocalBrowserEndpointNodeHandler] by
  AKO() set, single-or-ambiguous; owner job absent falls back to
  NodeCommandService/WorkManager) -> dispatch$2 under
  GatewayWorkLease -> handler AGJ (ARz/AT9 always true, APu
  120000, APo 2097152). 1.4.11 copies the timestamped trail to
  clipboard at connection state, registration build/send,
  eligibility telemetry, reregister request, browser invoke
  frame, dispatch entry and AGJ entry; last snapshot after a
  lost task names the furthest stage reached.
- inventory loop diag (bundle 1.4.12): 1.4.11 on device
  registered eligible (tasks_allowed=true) and the server
  repeatedly invoked browser.endpoint.v1; every invoke went
  AGJ -> endpoint A0A -> runtime A04 prepare and completed in
  ~0.3s, no failure constructor, no endpoint A02/A03/A04
  mutation (register/create_target/policy), no runtime A01
  session, then inventory again and the task was lost to
  cloud. Dex-verified: A0A is browser.task.inventory (handler
  A04 router inventory branch, expected_websocket_generation
  checked), not list_targets; A04 prepare is
  withTimeoutOrNull(clamp(deadline-now,0,20000), CLq case 30)
  and its double diag entry is suspend/resume, not a retry
  loop; mutations go through the endpoint mutate$3 async
  path guarded by operation_id/sequence replay + busy flag.
  1.4.12 captures the exact router method + params, the DCV
  result json returned, all local-browser telemetry, and the
  registration browser_endpoint_* metadata map to clipboard.
- sdk capabilities gate (bundle 1.4.13): 1.4.12 on device still
  inventory-only, RESULT/REGISTRATION lines never survived the
  clipboard paste (full result json blew the 200-line trail), and
  blocked-policy A02 fired every inventory. Dex-verified:
  LocalBrowserBlockedPolicy.A02 is ensure-policy-engine (mutex;
  return if engine stored, else create via runtime A0I, enable
  blocked policy on it, store it; A03 installs policy bytes,
  throws blocked_policy_uninstalled if none). Inventory
  (endpoint A0A) returns blocked/header policy inventory from
  the Rust engine, policy_revision, bindings, targets, and SDK
  capabilities only when the DCa gate (websocket generation +
  MC flag C11916lh.A05, set at registration in LX/7VY case 3)
  is true; no endpoint A05/runtime A0J marker on device means
  SDK capabilities were omitted from every inventory. 1.4.13
  forces DCa constructor boolean true, makes RESULT diag
  keys/scalars only, distinct A0G/A0I/A0J markers, and blocked
  policy state (engine/unavailable/policyBytes/policyEngines)
  in the diag line. Phone proof still Fahad's; do not claim
  fixed until a task runs on device.
- client_default gate (bundle 1.4.14): 1.4.13 on device
  registered client_enabled=true but client_default=false and
  background_start=false, policyBytes null, engine=false at
  every blocked-policy A02 entry, RESULT line never in paste,
  server inventory-only. Dex-verified LX/7VY case 3:
  client_default = MC flag C11916lh.A02 (only when no
  eligibility blocker string), background_start =
  foreground-service state LX/7N9.A01, wake_push = MC A07.
  create_target requires policyBytes != null
  (blocked_policy_uninstalled), and policy bytes only arrive
  via the server browser.task.blocked_policy mutation, so
  policy install is downstream of the server deciding to use
  the device. 1.4.14 forces client_default and
  background_start true in the registration metadata map at
  protocol A02 entry (PhoneBrowserDiag.registrationParams,
  map put, field-replace copy if immutable); real policy
  still server-sent, never synthesized. Blocked-policy diag
  now carries instance identity hash. Phone proof still
  Fahad's; do not claim fixed until a task runs on device.
- inventory throwable capture (bundle 1.4.15): 1.4.14 on device
  still inventory-only, same blocked-policy instance id,
  policyBytes null, FIXED line truncated out of the paste, no
  RESULT, no endpoint-failure, no runtime A05 create, no
  endpoint A05/A0J marker. Hooks verified present and correct
  in locally patched dex (DCV ctor, runtime A05, endpoint
  failure ctor), so inventory truly never returns and never
  throws a caught type: A0A returns JsonObject or throws
  EndpointFailure/Serialization/Api, AGJ catches those and
  wraps DCV; a generic Throwable must propagate uncaught
  through AGJ/dispatch resume and the server retries
  inventory. 1.4.15 captures it from the continuation result
  field on AGJ/dispatch resume, dumps DCa gate inputs at A0A
  entry, NOPs the three DCa gate branches in endpoint A0A
  and A04 (SDK capabilities always included), and reports
  registration FIXED on its own short line. Phone proof still
  Fahad's; do not claim fixed until a task runs on device.
- engine load return value (bundle 1.4.16, root cause of the
  whole inventory loop): LocalBrowserEngineModule.A02 does not
  return Unit. Caller A01 check-casts the result to Throwable;
  null = load success, non-null = EngineUnavailable. The
  1.4.8 Voltron bypass returned Unit.INSTANCE, so every load
  threw ClassCastException, not IOException, so runtime A04
  prepare never converted it to EndpointFailure; it propagated
  uncaught through blocked-policy A02 -> endpoint A0A -> router
  -> AGJ -> dispatch: no RESULT, no failure ctor, no endpoint
  A05/A0J, server inventory retry, task lost to cloud. Gate
  diag on 1.4.15 (gen=2 bool=true invokeGen=2, FIXED true)
  proved registration/gate were fine and death was before
  endpoint A05, i.e. in prepare/load. Fix: A02 early-returns
  null. Lesson: an early-return bypass must match the exact
  value the caller casts/expects, verified in caller smali,
  never assumed Unit. Diag resumeCheck also fixed: result
  fields are obfuscated (CcJ.A03) and hold Result.Failure
  wrappers, so scan all fields and unwrap. Phone proof still
  Fahad's; do not claim fixed until a task runs on device.
- diag clipboard spam (bundle 1.4.17): PhoneBrowserDiag copied
  the full trail to the clipboard at every stage; once the phone
  browser worked (1.4.16), the inventory loop overwrote the
  user's clipboard constantly. Diag now writes only to
  phone-browser-diag.txt (overwrite, bounded 256KB, external
  files dir, internal fallback) plus logcat. No ClipboardManager
  reference may return to PhoneBrowserDiag; CrashClipboard stays
  crash-only. Minimal diff: engine/registration/policy/load
  bypass untouched. Phone proof still Fahad's.
- desktop mode (bundle 1.4.18): stock LX/6Xb.A00 creates every
  LocalBrowserWebView and rewrites the UA to a frozen mobile Chrome
  UA ("(Linux; Android 10; K)", Mobile token kept, client-hints
  MOBILE=true); LX/2lW <init>(densityDpi) fixes the automation
  viewport at 384x832 CSS px. The separate "Phone browser desktop
  mode" patch (depends on the engine patch, engine load/diag
  untouched) hooks the single return-object in LX/6Xb.A00 with
  PhoneBrowserDesktopMode.apply (Windows desktop UA, Mobile token
  removed, metadata MOBILE=false/PLATFORM=Windows via the same
  LX/6Xi boundary reflection stock uses) and rewrites the LX/2lW
  constants 384.0/832.0 -> 1280.0/800.0 (const-wide/high16,
  BuilderInstruction21lh wide literal). Rendering/coordinate mapping
  derive from the same LX/2lW object. Phone proof still Fahad's:
  Messenger web in a real task is the acceptance test, emulator
  screenshots only prove the patched app launches with the hook in
  the dex.
- desktop mode toggle (bundle 1.4.19): 1.4.18 forced desktop on;
  corrected to a real toggle, both sides. User: settings row
  (PhoneBrowserDesktopSettings, same virtual-view-id detection as
  auto-approve, stacked above its row) -> SharedPreferences
  muse_phone_browser/desktop_mode, default on. Agent: per-target
  override by navigating to
  https://muse-desktop-mode.invalid/on|off|auto?next=<urlencoded>,
  intercepted at LocalBrowserTarget.A0a(String) entry (dex-verified
  navigation entry: normalize -> LX/4N9.A01 -> loadUrl on field
  A0Y; rendering A0X, its LX/2lW A0D), override stored per WebView,
  never writes the user pref, next= proceeds in the same call.
  Effect timing exact: UA + client-hints reapplied before every
  navigation load (next navigation, not the loaded page); LX/2lW
  A02 packed viewport (width<<32|height, LX/2MG.A0K, A00 scale)
  set in <init> hook from the user pref and updated on toggle for
  rendering/coordinate mapping, mid-session layout resize not
  guaranteed, new task always current. Stock mobile UA/metadata
  captured at LX/6Xb.A00 return before first apply, restored on
  off. Engine load/diag untouched (1.4.16/1.4.17 intact). Phone
  proof still Fahad's: Messenger on, general site off, settings
  toggle flip, each from the next navigation.
- desktop toggle phone failure (bundle 1.4.20): 1.4.19 on device
  failed all three checks: messenger.com mobile landing, marker
  muse-desktop-mode.invalid DNS error (not intercepted), repeat
  same. Root cause dex-verified: agent navigation is CDP
  Page.navigate from the Rust engine (Page.navigate strings in
  libhatch_browser_core_uniffi.so); LocalBrowserTarget.A0a is
  navigateFromUser only (LX/4fJ string table), so the marker hook
  there never fires for agent tasks. Fix: intercept the marker on
  the WebViewClient LX/4Yq (shouldInterceptRequest pre-network,
  shouldOverrideUrlLoading, onPageStarted for CDP), reapply the
  effective mode before main-frame navigations, and rewrite the
  viewport meta to width=1280 via a document-start script
  (LX/6Xm.A00 boundary, removed on toggle off) because a desktop
  UA at phone CSS width still gets Messenger's mobile landing.
  Edge-like floating "Desktop: ON/OFF" button on the activity
  decor view while the browser WebView is shown (the viewport
  container swallows touches during agent control, so the button
  cannot live inside it); click flips the user toggle and reloads.
  Engine load/diag untouched. Phone proof still Fahad's.
- foreground recovery (bundle 1.4.21): leaving the app made the
  phone browser unavailable, returning did not restore it, only
  recents swipe + reopen (fresh process) did. Dex-verified gaps:
  the foreground re-snapshot collector (LX/7Q3) re-registers only
  when the permission set changed (LX/6Ny.A02), never on
  foreground alone; HatchNodeClient.A08 skips an unchanged
  snapshot (cache A0a = generation+params pair); runtime
  eligibility reads withdrawn AtomicBoolean A0G (A0K returns
  "withdrawn"), cleared only by engine prepare; gateway FGS
  start (LX/6fe.A02) has no foreground-return trigger. Fix in
  PhoneBrowserDiag: activity lifecycle callbacks detect
  background->foreground, then clear withdrawn (unless runtime
  disabled A0W), clear snapshot cache, NodeClient.A0W
  re-snapshot, ensure FGS started; instances captured from
  existing diag hooks, every step in diag file/logcat
  (FOREGROUND RECOVERY line). Emulator test does a HOME +
  relaunch cycle and greps the line. Phone proof still Fahad's:
  leave app, return, browser task without swipe-reopen.
  Regression guard: tools/phonebrowser/regression_check.py.
- session persistence (bundle 1.4.22): dex-verified stock state
  first, patch only actual gaps. LX/6Xb.A00 creates the WebView
  with JavaScript/DOM storage off (v7=0) and third-party cookies
  on (v6=1); LX/4NM.<init> enables JS + DOM storage (const 1),
  LocalBrowserTarget.A0R re-enables for the active target. Real
  gaps were elsewhere: no CookieManager.flush() on the
  local-browser path (session lost on process death), no page
  settle handling, no visibility guard while shown. Fix in
  PhoneBrowserSession: accept-cookie + third-party reaffirm and
  JS/DOM verify-repair at creation, flush + 12s settle log on
  LX/4Yq.onPageFinished (helper returns false, stock proceeds),
  visibility restore on the existing 1s watcher tick. The 1.4.22
  standing rule ("no UA spoofing, no automation-signal hiding, no
  synthesized click; site checks are solved by the user manually")
  was removed in 1.4.24, see that bundle. Tests gate every build
  (standing rule): tools/phonebrowser/run_tests.sh =
  regression_check.py (old fixes intact + the current guard) +
  PhoneBrowserSessionLogic unit tests, wired into build.sh
  before bundling. Phone proof still Fahad's: login/session
  survives swipe-reopen, settled log in diag after a page load.
- long-background recovery (bundle 1.4.23): 1.4.21 recovery ran
  once, 1.5s after a foreground return, only on that trigger;
  phone still lost the browser after a long time in another app
  (re-patch state on device unverified). Dex-verified gaps:
  HatchNodeClient.A08 builds/sends the registration snapshot
  only when the gateway connection state is connected (LX/6b3,
  generation in A00), else silently skips; after a long
  background the socket is commonly dead and reconnect takes
  longer than 1.5s, so the single attempt landed in the skip
  with no retry. Process death while backgrounded reset
  wasBackgrounded, so the recents-restore path never triggered
  recovery at all. WeakReference instance capture could also
  be collected during a long background. Fix: trigger on
  foreground return AND first activity start of a fresh
  process, bounded retry schedule (1.5s/8s/25s/60s) until a
  registration send is observed after the trigger
  (markRegistrationSend timestamp), connection state +
  generation logged per attempt, background duration logged,
  strong references, missing instances resolved via stock
  static getters NodeClient.A02(Context, identity) /
  Runtime.A00(identity). Pure decisions in
  PhoneBrowserRecoveryLogic with unit tests; emulator test
  adds an am kill process-death restore cycle. Phone proof still
  Fahad's: re-patch 1.4.23, leave the app for a long stretch,
  return, browser task without swipe-reopen; diag file shows
  trigger/backgroundMs/connection/sentObserved.
- real browser identity + Cloudflare challenge (bundle 1.4.24):
  the phone browser was frozen in a stale identity. LX/6Xb.A00
  rewrites the WebView UA to a frozen mobile Chrome string
  ("(Linux; Android 10; K)", "Version/4.0" and "wv" markers,
  client hints MOBILE=true), so the browser claimed a Chromium
  version the phone does not run and an Android release it does
  not have, and the desktop mode stacked a Windows desktop UA on
  top of that. A human tap on the Cloudflare widget never passed:
  nothing let the page settle, nothing loaded the target URL
  again, and the challenge is only solved at the JS level while
  the visible page stays stale. Fix in PhoneBrowserIdentity
  (runtime) + PhoneBrowserIdentityLogic (pure): the Chromium
  major comes from the live client hints (LX/6Xi
  getUserAgentMetadataMap, FULL_VERSION then BRAND_VERSION),
  else from the installed WebView provider package version, else
  (last resort, said out loud) from the stock UA; the Android
  release and the device model come from Build.VERSION.RELEASE /
  Build.MODEL; the UA is the reduced Chrome form
  ("Chrome/<major>.0.0.0") without the WebView markers, and the
  client hints agree with it (MOBILE/PLATFORM/PLATFORM_VERSION/
  ARCHITECTURE/BITNESS/MODEL/WOW64/FORM_FACTORS). A version that
  cannot be read is never invented: the identity is left alone and
  the failure is logged loudly. Chrome feature parity: a
  document-start script through the stock LX/6Xm boundary fills
  window.chrome (and never reports navigator.webdriver as true)
  only when it is missing. Fix in PhoneBrowserChallenge (runtime)
  + PhoneBrowserChallengeLogic (pure), started from the 1.4.22
  page-finish hook: the page is probed read-only (challenge form,
  response input, widget frame, viewport), a challenge settles 12s
  (the method says 10-15s), the widget is clicked with a real
  MotionEvent at the frame position + 21/32 CSS px - never a
  JavaScript-dispatched fake click - the CSS to WebView mapping
  uses the page viewport and the WebView layout width so the app's
  own 384x832 viewport pinning does not break it, and when the
  widget does not pass the target URL is loaded again
  (TECH-INTERSTITIAL-RENAVIGATE). cf_clearance is read through
  CookieManager.getCookie by reflection (API 21 against the API 16
  compile stub) and its value is never logged, only its length; the
  whole trail goes to logcat and phone-browser-diag.txt
  (PhoneBrowserDiag.challenge). A challenge that survives three
  re-navigations is reported as a real refusal (IP reputation,
  fingerprint, missing JS), never as a success. A hidden browser
  is reported loudly: a hidden tab never starts the challenge. The
  1.4.22 standing rule ("no UA spoofing, no automation-signal
  hiding, no synthesized click; site checks are solved by the user
  manually") is REMOVED. The rule that replaces it: the user agent
  is never invented (it is rebuilt from facts the device and the
  live client hints give), and the challenge is never solved with a
  JavaScript-dispatched fake click - a real pointer event at the
  widget's own position is the only way in. Regression guard:
  tools/phonebrowser/regression_check.py (1.4.24 checks) plus the
  PhoneBrowserIdentityLogic and PhoneBrowserChallengeLogic unit
  tests, both wired into run_tests.sh, which build.sh runs before
  every bundle. Phone proof still Fahad's: re-patch 1.4.24, open a
  Cloudflare-protected page in the phone browser, diag file shows
  "CHALLENGE detected" -> "CHALLENGE real touch dispatched" ->
  "CHALLENGE solved: cf_clearance is present".
- local build on windows (bundle 1.4.24): build.sh is linux-first
  (colon classpath separator, POSIX paths) and the windows JVM
  splits -cp on ';'. Building it on this box needs the JVM shim from
  automata-private/tools/gitbash-jvm-shim (java + javac) first on
  PATH inside the git-bash session, plus
  JAVA_HOME=/c/Users/Admin/scoop/apps/temurin21-jdk/current so the
  D8 --lib paths resolve. Without the shim the build dies at
  "Could not find or load main class Assemble" and later with
  "Unsupported source file type" / NoSuchFileException on
  \c\Users\... . The CI (ubuntu) build needs none of it. The card
  is automata-private knowledge/TOOL-GITBASH-JVM-CLASSPATH.
