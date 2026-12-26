# Muse Hands Phase 2

Native Android companion for Muse-controlled Galaxy S22 Plus bridge.

Phase 2 (v0.4.1): draggable Stop pill, on top of v0.4.0.
See the v0.4.1 and v0.4.0 notes below: signed `wake` command,
reconnect watchdog, persistent partial wake lock, FCM wake
channel.

- v0.4.1 draggable Stop pill (26 Dec 2026): the floating
  "Stop Muse" overlay can now be dragged to move it, at
  Prashant's request. Tap-vs-drag decision and position math
  live in OverlayDragPolicy (JVM-tested): a press becomes a
  drag only once the finger moves beyond the scaled touch
  slop; any press that never became a drag is a tap and fires
  stopAll("overlay_stop") via performClick, exactly as before,
  however long it was held (no tap timeout, so a slow press
  can never be swallowed), and a drag never fires Stop.
  ACTION_CANCEL is never a tap. Drag updates
  WindowManager.LayoutParams under the unchanged TOP|END
  gravity, clamped on screen against the current window
  metrics. The position persists (State overlay_x/overlay_y)
  when a drag ends and is restored on every showOverlay,
  clamped again once the view is measured so a stored
  position can never restore off-screen after rotation or a
  resolution change; default stays x=24, y=120 when nothing
  is stored. Gesture-in-flight full removal/restore,
  notification Stop and in-app Stop are unchanged. Physical
  retest pending (drag feel, tap reliability, restore after
  reboot/rotation); do not claim pass.

- v0.4.0 wake reliability (26 Dec 2026): built after a day when the
  S22 appeared unreachable. Audit found the failure was in the
  separate Muse device-pairing channel (device.list showed the
  phone offline from 11:38), NOT in this bridge: a live
  `s22ctl status` the same afternoon returned OK from v0.3.5 with
  the persistent server running (uptime ~48.7h) and
  battery_optimization_exempt true. Prashant also confirmed the
  Muse Hands battery setting is Unrestricted, so app battery
  optimisation was not the cause; do not re-assert it. Changes:
  (1) New signed `wake` control command: fully validated like any
  command (signature, session, expiry, replay, self-package only)
  BEFORE waking, then wakes screen, dismisses a non-secure
  keyguard, and returns full device status with woke /
  was_screen_on / was_keyguard_locked. It never dispatches to the
  accessibility service and never relocks (explicit wake intent);
  secure lock still returns secure_lock_requires_user. Helper:
  `s22ctl.py wake`.
  (2) Reconnect watchdog: while the connection is enabled, a
  Handler watchdog (WatchdogPolicy, JVM-tested) polls the
  listener every 30s, re-scans VPN networks when the address is
  unknown, and re-ensures the server with capped exponential
  backoff (30s to 300s). Previously recovery depended solely on
  VPN callbacks plus a bind-retry budget of 5. NetworkCallback
  now also handles onCapabilitiesChanged. onTaskRemoved restarts
  the service if a connection is live (never after Stop/revoke).
  (3) Partial wake lock held while persistent mode is on
  (WakeController.setPersistentHold), so Doze cannot freeze the
  listener/watchdog with the screen off; released on Stop/revoke,
  destroy and in timed mode. Dim keep-awake behaviour unchanged.
  (4) Battery exemption state is now first-class: the in-app
  battery button shows "unrestricted (exemption held)" and
  disables when held (ConnectionPolicy.batteryButtonLabel), and
  status adds battery_optimization_state,
  tailscale_battery_optimization_exempt (Tailscale being
  optimised away kills the transport even with Muse Hands
  exempt), persistent_wake_lock_held and health.watchdog_failures.
  (5) FCM wake channel: see "FCM wake channel" section. Firebase
  project muse-hands-afb18 set up by Prashant 26 Dec 2026;
  google-services.json is baked in at build time by build.sh
  (converter validates the package name and fails loudly on
  mismatch). Physical retest pending for all of v0.4.0; do not
  claim pass.
- v0.3.5 WhatsApp whitelist (approved 24 Dec 2026): com.whatsapp
  removed from hard blocks and seeded if installed (seed migration
  revision 3, tombstone-respecting). Companion mode only: install
  official WhatsApp on S22, do not register the number there, choose
  Link as companion device and scan its QR from the primary phone
  (Settings, Linked devices). Primary must connect every 14 days or
  companions log out. Guardrails in WhatsAppPolicy, enforced
  phone-side: send tap (label Send or id/send) and IME enter need
  the approved flag; max 10 approved performed sends per calendar
  day persisted on phone, then whatsapp_daily_cap; group-admin and
  bulk labels/resource IDs (create/new group, add/remove
  participant/member, make admin, new broadcast/broadcast list,
  invite via link, copy/share/reset link) return
  whatsapp_guardrail_blocked even with approved flag, on element,
  swipe-endpoint and coordinate-label paths. WhatsApp Business
  (com.whatsapp.w4b) stays hard-blocked. Limits: phone sees labels
  and resource IDs only, so an icon-only control with a misleading
  or absent label relies on chat approval and honest coordinate
  labels; ADB input bypasses Muse Hands policy entirely and must
  not be used for WhatsApp sends or group actions. Existing chats
  only, read only named chats, stop on any warning: chat protocol,
  not phone-enforced.
- v0.3.5 Northern gate fix: service labels containing "court
  booking" or ending "booking" (40 Minute Squash Court Booking) no
  longer need approval; Confirm booking, Cancel booking, pay,
  checkout, send, delete and submit still gate.
- Persistent connection is default: Prashant starts it once, session
  ID is stable and persisted, listener stays live indefinitely until
  Stop/revoke, survives app process death (sticky foreground service)
  and reboot/app update (boot receiver), rebinds when Tailscale VPN
  returns. Optional 10-minute timed lease still available.
- v0.3.3 session/version/gesture fix: any persisted session ID is
  reused on every start/resume/upgrade; only Stop/revoke clears it,
  so only the first start after Stop/revoke mints a new ID. Start
  button shows "Persistent connection already live" and is disabled
  while live with server running, or "resume server (same session)"
  if server died; timed button disabled while persistent live.
  Status/UI version reads PackageInfo versionName (was hardcoded
  0.3.1 in the 0.3.2 APK). Coordinate tap is now a 3-point 2px
  micro-move stroke, 120ms default (clamp 100-180ms), explicit
  default display, dispatched on main thread from the accessibility
  service instance, Stop overlay made FLAG_NOT_TOUCHABLE during the
  gesture; diagnostics add stroke_points, micro_move_px,
  overlay_passthrough, dispatch_on_main_thread, and status
  diagnostics add can_perform_gestures/can_take_screenshot.
  Physical retest pending; do not claim pass.
- v0.3.4 overlay-removal fix: physical v0.3.3 preserved session,
  reported correct version and can_perform_gestures true; coordinate
  tap worked in LinkedIn (Network 326,2230, screen changed) and
  swipe worked in LinkedIn, but Tesco Search pill 540,1075 and
  bottom Search were ignored at 120ms and 400ms long press,
  screenshot unchanged. Likely Tesco obscured-touch/anti-automation
  keyed on Stop overlay presence. Coordinate gestures and swipe now
  fully remove the Stop overlay view (removeViewImmediate), wait
  2 frames/layout (bounded 750ms) before dispatch, and restore it
  after the gesture callback/failure; showOverlay is suppressed
  during the gesture so it cannot be re-added mid-flight, and
  restore never resurrects it after Stop/revoke. Notification Stop
  and in-app Stop remain available throughout. Diagnostics replace
  overlay_passthrough with overlay_removed and
  overlay_remove_wait_ms (coordinate and swipe). Physical retest
  pending; do not claim pass.
- Wake-and-dismiss: signed app command is validated fully, including
  replay, before waking, so replayed/denied commands never wake or
  unlock the phone. It then wakes screen and dismisses a non-secure
  keyguard (None/Swipe); secure PIN/pattern/password cannot be
  bypassed and Muse never enters it (`secure_lock_requires_user`).
  Relock-after-task runs on every post-wake path, including failures,
  when enabled. Status/observe_self do not wake and succeed while
  locked; status reports screen_on, keyguard_locked,
  keyguard_secure, charging, Tailscale, battery-exemption and health.
- Self-protection: Muse Hands itself is denied for every app action
  (`package_denied`); only status/observe_self expose self state.
  A signed command cannot drive MainActivity to whitelist apps or
  replace the pairing key. Replacing a saved key in-app needs an
  explicit confirmation dialog.
- Screenshot: `screenshot` via AccessibilityService.takeScreenshot,
  whitelisted foreground only, overlay fail-closed before and after
  capture (own Stop overlay and keyboard-by-window-type tolerated;
  heads-up banners, unknown overlay/system windows and unfocused
  unknown app windows block), JPEG max width 1080 quality 80 with
  quality/scale steps under a 1.4M-char base64 response cap, returned
  in response only, never stored on phone. Helper saves JPEG to
  `--out` file and prints metadata only.
- Coordinate gestures: `tap_at` / `long_press_at` bound to latest
  screenshot snapshot ID (30-second freshness), normalised 0-1000 or
  pixel coordinates, foreground verified before/after, Stop cancels.
  Non-empty `--label` is mandatory (helper and phone enforce it);
  consequential label or `--consequential` requires `--approved`
  after chat approval. Coordinates map against real display metrics
  (the dispatchGesture/takeScreenshot coordinate space);
  rotation/aspect change
  makes the screenshot snapshot stale. Screenshot and tree snapshots
  are invalidated after open_app/back/home/snapshot/coordinate/type
  actions.
- v0.3.2 coordinate-tap fix: physical v0.3.1 tap_at returned
  action_performed but Tesco screen was unchanged at Search
  540,1075, bottom Search 540,2160 and In-store list 540,1280
  (targets verified against 1080x2340 screenshot). Likely causes
  fixed: helper forced duration_ms=300 overriding the 80ms phone
  tap default; stroke was a 1px diagonal held 300ms; display size
  came from getMaximumWindowMetrics (window bound, may exclude
  system bars) instead of real display metrics; Stop overlay lacked
  FLAG_NOT_TOUCH_MODAL. Now helper omits duration by default, phone
  clamps tap_at to 50-150ms, stroke is single-point, callback is
  awaited on the main looper, and every coordinate result carries
  diagnostics: requested/actual coordinates, screenshot and display
  dimensions, requested/effective duration, dispatched, callback
  completed/cancelled/timeout, elapsed ms. Physical retest pending;
  do not claim pass until screenshot after tap changes.
- Text fallback: `type_text` sets text on the focused editable node
  if the app exposes one. Android AccessibilityService has no
  keyboard-injection API; pure canvas fields return
  `no_focused_editable`, workflow is screenshot plus `tap_at` on
  on-screen keyboard keys. No custom InputMethodService (would
  replace Prashant's keyboard).
- App manager UI: installed launchable apps with label, package,
  search and whitelist toggles; hard-blocked apps disabled with
  reason; seed/manual whitelist and removal tombstones preserved.
  Launcher-intent query only, no QUERY_ALL_PACKAGES.
- Keep-awake dim toggle while persistent, relock-after-task toggle
  for tasks that woke a locked phone, battery-exemption request UI.

Consequential actions (buy/pay/book/cancel/delete/send/submit/post/
reply/save/share/upload/follow/block/report/confirm/order/subscribe/
clip/redeem/proceed/accept/agree/authorise/donate and similar labels
or resource IDs) require the signed approval flag, set only after
Prashant approves in chat. Password/passphrase/OTP/TOTP/2FA/MFA/PIN/
CVV/CV2/IBAN/sort-code/account-number/expiry/secret fields are never
typed into. Hard-blocked apps (WhatsApp Business/Telegram/Signal/Discord/SMS,
Gmail/Outlook/email, Tailscale, Samsung Device Care, banking incl.
Chase/First Direct/TSB/Virgin Money/PayPal/Klarna/Amex/Curve/
Trading 212/Vanguard, authenticators, password managers, Settings,
installer, Play/Galaxy Store, permission controller, SystemUI,
GMS/wallet/pass) can never be whitelisted. Physically remove them
from the spare anyway; hard-block is defence in depth, not custody.

Whitelist is generic: seed apps (Amazon, Tesco, The Northern,
Mindbody, Better UK, LinkedIn, Reddit, AliExpress, WhatsApp) are whitelisted by
versioned seed migration if installed; any other installed launchable
app can be toggled in the app manager or added by package name, no
code change. Removals are tombstoned and never re-seeded.

Security note: persistent unattended access raises the stakes of the
tailnet boundary. Tailscale ACL allowing only Muse VM to S22 port
8765 is strongly recommended, plus disable key expiry only for this
spare device. Signed, expiring, replay-proof commands and Stop/revoke
remain the phone-side boundary.

## APK

- File: `muse-hands-phase2.apk`
- Package: `com.prashantroy.musehands`
- Version: `0.4.0`, version code 14, min SDK 31, target SDK 34
- SHA256: `45f909990b44734127252790efde8e6fc1d0d9360567c8020de276f964c776a9`
- Signing certificate SHA256 fingerprint: `31:3a:86:5a:f0:3d:c0:28:04:46:81:33:bf:9f:8a:80:0a:00:31:2d:b9:9b:66:be:c1:3f:bb:f0:12:6c:80:43`
- Signing certificate SHA256 fingerprint: `31:3a:86:5a:f0:3d:c0:28:04:46:81:33:bf:9f:8a:80:0a:00:31:2d:b9:9b:66:be:c1:3f:bb:f0:12:6c:80:43`
- Signing: stable local release keystore under `tools/signing/`, gitignored, never commit keystore or password. Back it up privately if updates must preserve app state.

v0.1.4 incorporates the Gemini errors review
(`gemini-errors-review.md`). Critical fix: per-connection exceptions in
the accept loop are isolated, so one malformed request, dropped client or
parser stack overflow no longer kills the listener for the lease. Also:
total 5-second request deadline (slowloris), duplicate-header rejection,
bad Content-Length returns 400 instead of throwing, header terminator
required with stray-CR handling, Policy Long-only timestamps with
issued-at overflow guard, StrictJson depth limit and invalid UTF-8
rejection, audit log sanitisation, lease stop commits synchronously,
helper status-code parsing and keygen umask. Manifest verified in the
built APK: INTERNET, FOREGROUND_SERVICE_SPECIAL_USE and
foregroundServiceType specialUse present, version 0.1.4 code 5. Security
policy unchanged, same signing key, installs as update.

v0.1.3 fixes replay still failing on physical v0.1.2: same command UUID
accepted twice. Root cause was the prune predicate in `ReplayDb`:
`expires_at + 5 < ?` with Android `delete()` binding the argument as TEXT.
The arithmetic expression has no column affinity, and in SQLite any INTEGER
sorts before any TEXT, so the comparison was always true and every replay
row was pruned before the exists check ran. Predicate is now
`expires_at + 5 < CAST(? AS INTEGER)`. Audited all other SQL: the only other
query compares `command_id` TEXT to TEXT, inserts bind `expires_at` as a
long through ContentValues, no other numeric SQL comparisons exist.
Regression test `tests/test_replay_sql.py` extracts the actual predicate
from `ReplayDb.java` and runs it against real SQLite with a TEXT bind.
Security policy unchanged, same signing key, installs as update.

v0.1.2 attempted to fix the physical S22 replay bug found in v0.1.1. Status and
`observe_self` succeeded through Tailscale, and wrong-session and expired
commands were rejected, but the same command UUID sent twice returned ok
both times. Root cause: `ReplayDb` used
`insertWithOnConflict(..., CONFLICT_IGNORE) != -1` as the new-row test.
When SQLite ignores a conflicting insert, Android can surface the previous
last-insert rowid instead of -1, so a replay looked newly inserted. Replay
checking now canonicalises the UUID, explicitly queries for an existing row,
and inserts with `insertOrThrow`, all inside one SQLite transaction; any
database error fails closed. Regression tests cover same UUID, UUID case
variant, pruning and store failure. Security policy unchanged, same signing
key as v0.1.0/v0.1.1, installs as update and preserves pairing and replay DB.

v0.1.1 fixes the physical S22 `EADDRINUSE` bug: duplicate VPN callbacks
(`onAvailable` plus `onLinkPropertiesChanged`) could spawn competing server
threads before either assigned the socket, and the loser overwrote the
running state. The listener now binds synchronously under a synchronized
lifecycle lock before its accept thread starts, repeated ensure calls for
the same live address are no-ops, `SO_REUSEADDR` is set before bind, bind
failures retry a few times with backoff, and running/last-error state is
read from the lifecycle owner. Security policy unchanged. Same signing key
as v0.1.0, so it installs as an update and preserves pairing.

Verify before install:

```sh
sha256sum muse-hands-phase2.apk
```

## Security model

- Listener binds only to Tailscale VPN interface IPv4 found through `ConnectivityManager.NetworkCallback`, `TRANSPORT_VPN`, `removeCapability(NET_CAPABILITY_NOT_VPN)`. Never `0.0.0.0` or `::`.
- Listener and client socket close when lease stops, expires or VPN drops. Port closed, not 403, when no lease.
- Commands are `POST /v1/command`, body at most 16 KB, chunked encoding rejected.
- Signature header `X-Muse-Signature`, base64url Ed25519 over exact raw body bytes with domain separation `muse-hands-v1\nPOST\n/v1/command\n`.
- Verify before parse. Strict JSON parser rejects duplicate keys, unknown fields and trailing data.
- BouncyCastle lightweight `Ed25519Signer`, jar SHA256 `add5915e6acfc6ab5836e1fd8a5e21c6488536a8c1f21f386eeb3bf280b702d7`. No JCA provider registration.
- Strict UUID command ID, TTL at most 30 seconds, issued at most 5 seconds future, SQLite persisted replay cache.
- Persistent connection started physically on phone once; stable
  session ID persisted; sticky foreground service plus boot receiver
  resume it after process death, reboot and app update until
  Stop/revoke clears the enabled flag and session ID. Optional
  10-minute timed lease. Floating Stop overlay if granted,
  notification Stop fallback, in-app Stop, always available while live.
- Stop atomically increments a process-monotonic generation, closes
  sockets, releases wake locks and gates dispatch; service recreation
  cannot resurrect an old generation. Floating Stop overlay has no
  keep-screen-on flag; dim keep-awake toggle is the only keep-awake,
  and timed mode forces it off.
- Validate-before-wake: signature, envelope, session, expiry,
  approval, package policy (self denied) and replay all pass before
  any wake. Post-wake generation/accepting/keyguard are rechecked.
  Signed app commands wake and dismiss non-secure keyguard; secure
  lock returns `secure_lock_requires_user`, never PIN entry.
  Status/observe_self report lock state without waking.
- Tailnet addresses are read from VPN networks only
  (TRANSPORT_VPN, not NOT_VPN) with strict dotted-quad parsing, so
  carrier CGNAT on cellular is never reported as Tailscale.
- Audit log capped at 256 KB with one rotation, no raw bodies logged.
- Backup and device transfer disabled (`allowBackup=false` plus
  `dataExtractionRules` excluding all domains). No cleartext-traffic
  flag, no full-screen-intent permission. Exported false except
  launcher activity. Special-use foreground service. Notification
  permission requested on Android 13+.
- Default deny. Observe/actions only for user-whitelisted packages;
  self denied for app actions. Foreground verified before/after each
  action; open_app rejects hard-blocked foreground (empty/self/
  launcher/target explicitly allowed) and never suppresses
  overlay_present. Element IDs bound to a snapshot (60-second cache,
  refcounted so unbind/invalidation cannot recycle nodes under a live
  action; screenshot+tree snapshots invalidated after mutating
  actions). Interactive windows inspected fail-closed: windows==null
  blocks, keyboard tolerated by window type only, SystemUI only as
  narrow unfocused status/nav bars, unknown overlay/system windows
  block, screenshot rechecks overlays after capture.
- Observe traverses every interactive window matching the expected
  package (active/focused first), not only the active root, with
  include-not-important-views and report-view-IDs accessibility flags
  for Compose/WebView hierarchies. Returns pruned tree (role, class,
  text, content description, hint, state description, pane title,
  tooltip, view ID, bounds, window index, clickable/long-clickable/
  enabled/checked/selected/focused/scrollable/password/editable),
  redacted for password,
  OTP-in-context, card (Luhn), email, phone, labelled account/Clubcard
  numbers and full postal addresses; prices, postcodes alone, ASINs,
  aisle/court numbers and times preserved. Default 200 elements, max
  300, offset pagination against snapshot_id, 120 KB response cap.
  If pruning would return nothing despite raw nodes, structural fallback
  elements are returned instead of a silent empty tree. Observe and
  status carry safe diagnostics counts only (raw/kept/invisible/
  empty-bounds/no-signal/text/clickable/webview/compose-like/view-ID
  nodes, windows, matching windows, fallback used); status reports the
  foreground package only when self or whitelisted, otherwise "other".
- Accessibility config: retrieve window content, interactive windows,
  include not-important views, report view IDs, gestures,
  canTakeScreenshot true. Screenshot only per signed command,
  whitelisted foreground, overlay fail-closed, JPEG capped, never
  stored on phone; coordinate gestures bind to screenshot snapshot
  under 30 seconds old.

## Build

Toolchain is workspace-local under `tools/`, not system-wide:

- Temurin JDK 17.0.21.1+2, SHA256 verified.
- Android command-line tools 11076708, SHA256 recorded in build notes below.
- Android platform 34 and build-tools 34.0.0 downloaded directly from Google repository, SHA1 verified against repository metadata because `sdkmanager` failed through VM proxy authentication.

Rebuild:

```sh
cd ~/workspace/s22-bridge
./build.sh
```

Tests:

```sh
cd ~/workspace/s22-bridge
tools/jdk17/bin/javac -encoding UTF-8 -cp android/libs/bcprov-jdk18on-1.78.1.jar -d build/test-classes \
  android/src/com/prashantroy/musehands/Ed25519.java \
  android/src/com/prashantroy/musehands/Policy.java \
  android/src/com/prashantroy/musehands/Phase2Policy.java \
  android/src/com/prashantroy/musehands/ConnectionPolicy.java \
  android/src/com/prashantroy/musehands/WatchdogPolicy.java \
  android/src/com/prashantroy/musehands/OverlayDragPolicy.java \
  android/src/com/prashantroy/musehands/PushPolicy.java \
  android/src/com/prashantroy/musehands/StrictJson.java \
  android/src/com/prashantroy/musehands/ServerLifecycle.java \
  android/src/com/prashantroy/musehands/ReplayGate.java \
  android/src/com/prashantroy/musehands/AppPolicy.java \
  android/src/com/prashantroy/musehands/SeedMigration.java \
  android/src/com/prashantroy/musehands/Redactor.java \
  android/src/com/prashantroy/musehands/TreePruner.java \
  android/src/com/prashantroy/musehands/Consequential.java \
  android/src/com/prashantroy/musehands/WhatsAppPolicy.java \
  tests/java/PolicyTest.java tests/java/ServerLifecycleTest.java \
  tests/java/ReplayGateTest.java tests/java/Phase1Test.java \
  tests/java/Phase2Test.java
tools/jdk17/bin/java -cp build/test-classes:android/libs/bcprov-jdk18on-1.78.1.jar PolicyTest
tools/jdk17/bin/java -cp build/test-classes ServerLifecycleTest
tools/jdk17/bin/java -cp build/test-classes ReplayGateTest
tools/jdk17/bin/java -cp build/test-classes Phase1Test
tools/jdk17/bin/java -cp build/test-classes Phase2Test
python3 tests/test_replay_sql.py
python3 tests/test_helper.py
python3 tests/test_push_wake.py
```

Current results: 29 policy, 19 server lifecycle, 7 replay gate, 81 Phase 1, 297 Phase 2 (persistent/watchdog/battery/wake/FCM-policy/draggable-pill included), 2 replay SQL, 17 helper and 10 push-wake tests passed (462 total).

## FCM wake channel

Purpose: the one gap the Tailscale bridge cannot close itself is
a dead app process: no process, no listener, nothing to connect
to. A high-priority FCM data message makes Play services start
the app process to deliver it. The push is a doorbell, not a
key (PushPolicy, JVM-tested):

- Payload is exactly `{"type":"wake"}` plus an optional
  `sent_at`. Any push carrying command-shaped keys is ignored
  whole. A push never wakes the screen, dismisses keyguard, or
  performs an app action.
- On a valid wake ping, PushWakeService restarts LeaseService
  ONLY if a persistent connection is live. After Stop/revoke a
  ping does nothing, so a stale token can never resurrect a
  revoked connection.
- All real commands still arrive over the signed Tailscale
  channel and pass full Policy validation. Use `s22ctl.py wake`
  for the signed screen wake once the connection is back.

Setup state (26 Dec 2026): Firebase project `muse-hands`
(Project ID `muse-hands-afb18`, Spark plan, Analytics off)
created by Prashant; Android app registered for package
`com.prashantroy.musehands`. `google-services.json` sits at the
repo root (gitignored, mode 0600): build.sh converts it to the
four config strings (tools/google_services_to_res.py, package
validated) and bakes them in. Without the file the build uses
checked-in PLACEHOLDER values, PushPolicy reports
not_configured, Firebase is never initialised (no
FirebaseInitProvider is declared; PushWake.ensureInit is manual
and gated), and the app behaves exactly like v0.3.5. The SDK
binaries come from tools/fetch_firebase.py (firebase-messaging
24.1.0 dependency set in tools/firebase-sdk/, gitignored);
build.sh merges their resources and hand-merged manifest
components, there is no Gradle here.

Phone side: after installing a real-config build and starting
the persistent connection once, `s22ctl.py status` shows
push_state (token_received on success) and push_token. Save the
token for the sender:

```sh
python3 helper/s22ctl.py status   # copy push_token
printf '%s' '<push-token>' > ~/.config/muse-hands/push-token.txt
chmod 600 ~/.config/muse-hands/push-token.txt
```

VM sender: `helper/push_wake.py` mints a Google OAuth token from
a Firebase service-account key (RS256 JWT via openssl, same
pattern as s22ctl's Ed25519) and POSTs the bare wake ping with
android priority HIGH:

```sh
python3 helper/push_wake.py \
  --service-account ~/.config/muse-hands/firebase-service-account.json
# token defaults to ~/.config/muse-hands/push-token.txt
```

Outstanding setup steps for Prashant (26 Dec 2026):
1. Two service-account private keys were generated during
   console setup for
   firebase-adminsdk-fbsvc@muse-hands-afb18.iam.gserviceaccount.com.
   Delete ONE key in the Firebase console (Project settings,
   Service accounts) so only one private key exists, and hand
   the surviving JSON to Muse via the Secure Vault. Muse saves
   it to ~/.config/muse-hands/firebase-service-account.json
   (mode 0600, outside the repo). The sender cannot run until
   this is done; nothing else blocks on it.
2. The console did not show whether the Firebase Cloud
   Messaging API (v1) is enabled. In Google Cloud Console for
   project muse-hands-afb18, APIs & Services, confirm
   "Firebase Cloud Messaging API" is Enabled; the first
   push_wake send fails with a clear API-not-enabled error if
   it is not.
3. After installing v0.4.0: open Muse Hands once (or start the
   connection) so PushWake initialises and fetches the token;
   confirm push_state token_received in `s22ctl.py status`.

## Pairing

Generate Muse keypair. Private key stays on Muse VM, mode 0600, never commit it.

```sh
cd ~/workspace/s22-bridge
python3 helper/s22ctl.py keygen \
  --key ~/.config/muse-hands/ed25519.pem \
  --public-out /tmp/muse-hands-public-key.b64
```

Helper prints public key base64 and fingerprint. Paste public key into Muse Hands on S22, save, confirm phone fingerprint matches helper fingerprint exactly before starting lease. Re-pairing requires physical unlock and tap on phone.

QR pairing is not implemented in Phase 0. Helper prints a pairing payload JSON for later QR use.

## Install on S22 and unattended Samsung setup

Exact setup for unattended access:

1. Copy `muse-hands-phase2.apk` to S22, install over the current
   version (same signing key; pairing, whitelist and session state preserved).
   If Samsung Auto Blocker blocks sideload, disable it temporarily in
   Settings, Security and privacy, Auto Blocker; re-enable after.
2. Screen lock: Settings, Lock screen, Screen lock type, set **None**
   or **Swipe**. Secure PIN/pattern/password cannot be bypassed;
   Muse returns `secure_lock_requires_user` and never enters a PIN.
   Alternative: Extend Unlock with trusted place/device, accepting it
   may re-lock after restart or inactivity.
3. Tailscale: join tailnet, enable **Always-on VPN** for Tailscale
   (Settings, Connections, More connection settings, VPN, Tailscale
   settings). Ensure no other VPN app is active; Android allows one.
   In Tailscale admin: disable key expiry for this spare device, set
   ACL allowing only Muse VM to S22 port 8765.
4. Battery: Settings, Apps, Muse Hands, Battery, **Unrestricted**
   (or in-app battery button). Allow background/auto-run if Samsung
   offers it. Same Unrestricted for Tailscale. Also Device Care,
   Battery, Background usage limits, **Never sleeping apps**: add
   Muse Hands and Tailscale. Keep phone plugged in.
   Do Not Disturb on (no visual pop-ups) or disable heads-up
   notifications, so OTP/message banners cannot appear in
   screenshots; overlay checks fail closed, DND is the custody fix.
5. Open Muse Hands. Grant notification permission and floating Stop
   overlay permission (Appear on top).
6. Enable Accessibility: Open Accessibility settings, Installed apps,
   Muse Hands, turn on. Sideloaded app may need restricted settings
   first: Settings, Apps, Muse Hands, three-dot menu, Allow
   restricted settings, then enable. Confirm enabled/connected true.
   Note: updating the APK can require re-enabling accessibility if
   Samsung revokes it for the new version; check the status line.
7. App manager: confirm seed apps toggled on; toggle any other app
   on/off. Hard-blocked apps show disabled with reason.
8. WhatsApp companion mode only; remove other messaging, email/SMS, banking and
   password-manager apps from this spare phone. They are hard-blocked
   in Muse Hands, but unattended spare should not carry them at all.
   Never store primary payment cards or one-click checkout.
9. Tap **Start persistent connection (unattended)**. Note endpoint
   and session ID once; write helper config (below) so future Muse
   turns connect without a phone screenshot. Optional toggles: keep
   screen awake dim, relock after task.
10. v0.4.0 additions: confirm the status screen shows the push
    wake channel state (after this build, which has the real
    Firebase config baked in, it should reach token_received once
    the app has run with network and Play services available), and
    that the battery button reads "unrestricted (exemption held)"
    and is disabled. Then run the v0.4.0 physical test plan below
    before relying on unattended wake.
11. Stop/revoke any time: floating Stop, notification Stop, or in-app
    Stop. Revoke clears session ID; next start mints a new one and
    helper config must be rewritten.

## Helper use

Direct tailnet, if Muse process can route to S22 IP:

```sh
python3 helper/s22ctl.py status \
  --url http://<s22-tailnet-ip>:8765/v1/command \
  --session <session-id-from-phone> \
  --key ~/.config/muse-hands/ed25519.pem
```

Through Muse Tailscale proxy, explicit HTTP CONNECT to IP literal, port 3130:

```sh
python3 helper/s22ctl.py status \
  --url http://<s22-tailnet-ip>:8765/v1/command \
  --session <session-id-from-phone> \
  --key ~/.config/muse-hands/ed25519.pem \
  --proxy http://<proxy-host>:3130
```

Observe self:

```sh
python3 helper/s22ctl.py observe-self \
  --url http://<s22-tailnet-ip>:8765/v1/command \
  --session <session-id-from-phone> \
  --proxy http://<proxy-host>:3130
```

Signed wake (v0.4.0): wakes screen, dismisses non-secure
keyguard, returns device status. Validated (incl. replay) before
waking, self-package only, never relocks:

```sh
python3 helper/s22ctl.py wake
```

FCM wake ping (v0.4.0, revives a dead app process so the
persistent connection reconnects; grants no authority):

```sh
python3 helper/push_wake.py
```

Phase 1 app actions (package is expected/target; snapshot and element
come from observe; --approved only after Prashant approves in chat):

```sh
python3 helper/s22ctl.py observe --url http://<ip>:8765/v1/command \
  --session <id> --proxy http://<proxy-host>:3130 \
  --package com.amazon.mShop.android.shopping --limit 200
python3 helper/s22ctl.py open-app ... --package com.tesco.grocery.view
python3 helper/s22ctl.py tap ... --package <pkg> --snapshot <snapshot-id> --element e17
python3 helper/s22ctl.py set-text ... --package <pkg> --snapshot <id> --element e3 --text "oats"
python3 helper/s22ctl.py ime-action ... --package <pkg> --snapshot <id> --element e3
python3 helper/s22ctl.py scroll ... --package <pkg> --snapshot <id> --direction forward
python3 helper/s22ctl.py swipe ... --package <pkg> --snapshot <id> --x1 500 --y1 700 --x2 500 --y2 300
python3 helper/s22ctl.py wait-for-text ... --package <pkg> --text "Aisle" --timeout-ms 5000
python3 helper/s22ctl.py back ... --package <pkg>
python3 helper/s22ctl.py home ... --package <pkg>
python3 helper/s22ctl.py long-press ... --package <pkg> --snapshot <id> --element e9
# Consequential example, only after explicit chat approval:
python3 helper/s22ctl.py tap ... --package <pkg> --snapshot <id> --element e42 --approved
```

Persistent helper config, write once after starting connection:

```sh
python3 helper/s22ctl.py config \
  --url http://<s22-tailnet-ip>:8765/v1/command \
  --session <stable-session-id> \
  --key ~/.config/muse-hands/ed25519.pem \
  --proxy http://<proxy-host>:3130
# writes ~/.config/muse-hands/config.json (mode 0600)
python3 helper/s22ctl.py status
```

Phase 2 screenshot and coordinate actions:

```sh
python3 helper/s22ctl.py open-app --package com.tesco.grocery.view
python3 helper/s22ctl.py screenshot --package com.tesco.grocery.view \
  --out /tmp/tesco.jpg
# prints metadata incl snapshot_id; Muse views /tmp/tesco.jpg
python3 helper/s22ctl.py tap-at --package com.tesco.grocery.view \
  --snapshot <snapshot-id> --x 320 --y 45 --label "In-store tab"
python3 helper/s22ctl.py screenshot --package com.tesco.grocery.view \
  --out /tmp/tesco-instore.jpg
python3 helper/s22ctl.py tap-at --package com.tesco.grocery.view \
  --snapshot <snapshot-id> --x 500 --y 575 --label "Search"
python3 helper/s22ctl.py type-text --package com.tesco.grocery.view \
  --text "oats"
# if no_focused_editable: screenshot keyboard, tap_at each key
python3 helper/s22ctl.py long-press-at --package <pkg> \
  --snapshot <id> --x 500 --y 500 --label "product card"
# Consequential coordinate tap, only after explicit chat approval:
python3 helper/s22ctl.py tap-at --package <pkg> --snapshot <id> \
  --x 500 --y 900 --label "Checkout" --consequential --approved
```

Tesco playbook (canvas app, tree raw_nodes=5, screenshot perception):

1. `open-app` Tesco, `screenshot`. Confirm Online/In-store tabs.
2. `tap-at` **In-store** at top (user-confirmed required step),
   screenshot again. Read branch name from screenshot; do not
   hardcode branch. Branch seen 23 Dec 2026 was Didsbury Wilmslow Rd
   Express; confirm named branch with Prashant before lookups, use
   Change only with his instruction.
3. `tap-at` Search, then `type-text` named item; if
   `no_focused_editable`, screenshot keyboard and `tap-at` keys.
   Submit via keyboard search key coordinates from screenshot.
4. Screenshot results/product. Read stock, price, Clubcard price,
   unit price and aisle number from image. Flag anything unreadable
   as unverified; app stock is indicative, not shelf guarantee.
5. Save learned aisle locations and Prashant corrections to
   `workspace/shopping/store-layouts/tesco.md`, build walking-order
   list. Maximum 5 directed Tesco lookups initially, human-paced.
6. Approval-gated: add to basket, reserve slot, checkout, pay,
   Clubcard/payment changes. Default in-store shopping, no online
   order. Stop on sign-in challenge, OTP or account warning;
   Prashant handles on phone. Never tap Authenticate your Clubcard
   or enter credentials.

Seed package names: Amazon `com.amazon.mShop.android.shopping`, Tesco
`com.tesco.grocery.view`, The Northern
`com.fitnessmobileapps.thenorthernlawntennisclub` (branded Mindbody
app), Mindbody `com.mindbodyonline.connect`, Better UK
`com.innovatise.bettergll`, LinkedIn `com.linkedin.android`, Reddit
`com.reddit.frontpage`, AliExpress `com.alibaba.aliexpresshd`.

Mock local test:

```sh
python3 helper/s22ctl.py keygen --key /tmp/test-key.pem --public-out /tmp/test-pub.b64
python3 helper/mock_server.py --port 18765 --public-key-b64 <printed-public-key> --session test-session
python3 helper/s22ctl.py status --url http://127.0.0.1:18765/v1/command --session test-session --key /tmp/test-key.pem
```

## Physical test checklist

Partially done on S22 with v0.1.1: pairing, lease, floating Stop, status and observe-self through Tailscale, wrong-session and expired rejection passed; replay failed in v0.1.1 and v0.1.2, fixed in v0.1.3, hardened in v0.1.4 pending physical retest. Phase 0 is not proven until these pass on S22:

- Install with Auto Blocker and Play Protect behaviour noted.
- Pairing fingerprint matches helper and phone.
- Lease start shows endpoint, session ID, notification and floating Stop.
- Muse status and observe-self succeed through proxy CONNECT port 3130 to tailnet IP.
- Replay same command ID rejected, including after force-stop and restart inside TTL.
- Wrong key, expired command, TTL over 30 seconds, duplicate JSON key, oversized body rejected.
- LAN access from same Wi-Fi fails. Second tailnet device blocked by ACL and signature.
- Port refused when lease inactive.
- Stop overlay, notification Stop and in-app Stop close port immediately.
- Locked screen rejects commands.
- Tailscale disconnect closes listener, reconnect rebinds only to VPN IP, never falls back to LAN.
- Reboot does not auto-start lease.
- 24-hour idle wake test.

## Phase 1 physical test plan

Phase 0 core passed on S22 with v0.1.4 (status, observe-self, replay,
wrong session, expired, malformed-then-valid). Amazon full-control
physical test passed on v0.2.0 (open, search, typed query, readable
results with prices). Tesco observe returned 0 elements on v0.2.0;
v0.2.1 multi-window traversal, accessibility flags, structural
fallback and diagnostics need physical retest. Better opened to a
sparse Welcome tree. For each test app Prashant manually opens and
signs in himself
(Muse never enters credentials/OTP), starts lease, then Muse observes:

1. Amazon: open manually to a product page. Observe. Check price, variant,
   seller, delivery, stock readable; pagination works; tap search field,
   set-text a named product, ime-action, observe results. Stop before
   basket/checkout. Consequential tap without --approved must return
   approval_required.
2. Tesco: open manually, select branch himself. Observe home/search.
   Set-text one named item, ime-action, observe aisle/Clubcard price/
   stock if exposed. No basket/slot/checkout.
3. The Northern (branded Mindbody app): open manually to schedule.
   Observe court
   availability/fees if exposed. Scroll. No booking/cancel without
   explicit approval naming venue/court/date/time/duration.
4. Better UK: open manually to Hough End timetable. Observe, scroll.
   No booking/payment without explicit approval.
5. Generic app: add a harmless installed app by package name in Muse
   Hands, open it, observe and tap a harmless element. Remove it,
   observe must return package_not_whitelisted.
6. Hard block: try adding com.whatsapp.w4b or a banking app, must
   refuse. WhatsApp com.whatsapp whitelisted with guardrails above. Permission/payment overlay during observe must fail
   closed. Stop overlay mid-wait_for_text must cancel. Locked screen,
   wrong package, stale snapshot after action all reject.

Account risk caps carried into later phases: Amazon and Tesco maximum 5 directed checks initially, squash read-only early, physical final book, cancel or checkout tap considered.

## Phase 2 physical test plan

1. Install v0.3.4 over v0.3.3; pairing/whitelist/session preserved;
   accessibility still enabled or re-enable if Samsung revoked it.
   Status version must read 0.3.4. Tap Start Persistent again:
   button must show already live/disabled and session ID must not
   change; helper config must keep working with no screenshot.
2. Start persistent connection; write helper config; status from
   config only shows persistent, session, screen/keyguard/charging/
   Tailscale/health. Force-stop Muse Hands, reopen or wait for
   sticky restart; status succeeds with same session ID. Reboot
   phone, unlock once if Android requires first unlock after boot,
   status succeeds without starting connection again. Toggle
   Tailscale off/on; listener rebinds when VPN returns.
3. Screen off, non-secure lock: screenshot command wakes, dismisses,
   returns Tesco image. Secure PIN lock: returns
   secure_lock_requires_user, no PIN prompt driven by Muse.
4. Tesco: open, screenshot, tap-at In-store, screenshot, tap-at
   Search, type-text one item or keyboard tap-at fallback, read
   aisle/price/stock from screenshot. No basket/checkout.
   v0.3.4 tap retest: screenshot response must show raw/display
   1080x2340; tap-at Search pixel 540,1075 with no --duration-ms
   must return diagnostics actual_x/y 540/1075,
   effective_duration_ms 120, stroke_points 3, micro_move_px 2,
   overlay_removed true, overlay_remove_wait_ms about 2 frames,
   gesture_dispatched true, gesture_callback completed; floating
   Stop must be absent during the tap and back after it; screenshot
   after must change. Repeat bottom Search 540,2160, In-store list
   540,1280 and a LinkedIn coordinate tap, fresh screenshot/snapshot
   before each. Status diagnostics can_perform_gestures must be
   true. If Tesco still ignores with overlay_removed true, overlay
   presence was not the cause; next suspects are Tesco synthetic-
   touch filtering or target coordinates/state.
5. Coordinate safety: stale screenshot snapshot rejected after
   30 seconds, after an action and after rotation; tap-at without
   --label refused; consequential tap-at without --approved rejected;
   wrong package screenshot rejected. Self package open-app/observe/
   screenshot must return package_denied; status/observe-self succeed
   while locked. Replayed command with screen off must return replay
   without waking. Heads-up notification during screenshot must fail
   closed or be suppressed by DND. Tailscale off on mobile data must
   report tailscale_vpn_connected false (no carrier CGNAT).
6. App manager: search, toggle harmless app on/off, hard-blocked
   banking/Telegram disabled with reason, WhatsApp toggleable,
   removed seed not resurrected after restart.
8. WhatsApp v0.3.5: link S22 as companion (never register number),
   observe a named existing chat, send tap without --approved must
   return approval_required, New group tap-at with --approved must
   return whatsapp_guardrail_blocked, approved send to a test chat
   increments daily counter (audit whatsapp_send), 11th approved
   send same day returns whatsapp_daily_cap. Northern: 40 Minute
   Squash Court Booking service tap needs no approval, Confirm
   booking without --approved returns approval_required.
7. Stop/revoke: port closed, boot does not resurrect, old session
   rejected after new connection started.

## v0.4.0 physical test plan (wake reliability, pending)

1. Install v0.4.0 over v0.3.5; pairing/whitelist/session preserved;
   status version reads 0.4.0; helper config unchanged and working.
2. Signed wake: screen off, non-secure lock. `s22ctl.py wake`
   returns woke true with was_screen_on false; screen is on and
   unlocked after. Replayed wake (same command ID) returns replay
   and does not wake again. Wake with --package set to any app
   package returns package_denied. Secure PIN lock: wake returns
   secure_lock_requires_user, no PIN prompt driven by Muse.
3. Watchdog: with persistent live, kill the listener path by
   toggling Tailscale off for 2 minutes and back on; status must
   recover without opening the app, audit shows watchdog_rebind if
   the callback path missed it. Swipe Muse Hands away from
   recents: connection returns (onTaskRemoved restart), same
   session ID.
4. Push channel: status shows push_state token_received and a
   push_token; save token to ~/.config/muse-hands/push-token.txt.
   Force-stop Muse Hands (process dead), then
   `python3 helper/push_wake.py` (needs the service-account key
   step done): within a minute, `s22ctl.py status` succeeds with
   the same session ID, audit shows push_wake_reconnect.
   Stop/revoke first, force-stop, send push again: status must
   still fail (push never resurrects a revoked connection), audit
   shows push_wake_noop.
5. Battery state: status battery_optimization_state reads exempt
   (confirmed set by Prashant); record
   tailscale_battery_optimization_exempt value and set Tailscale
   Unrestricted too if it reads false.

## Files

- `android/AndroidManifest.xml`
- `android/src/com/prashantroy/musehands/MainActivity.java`
- `android/src/com/prashantroy/musehands/LeaseService.java`
- `android/src/com/prashantroy/musehands/ServerLifecycle.java`
- `android/src/com/prashantroy/musehands/Policy.java`
- `android/src/com/prashantroy/musehands/StrictJson.java`
- `android/src/com/prashantroy/musehands/ReplayDb.java`
- `android/src/com/prashantroy/musehands/ReplayGate.java`
- `android/src/com/prashantroy/musehands/Ed25519.java`
- `android/src/com/prashantroy/musehands/State.java`
- `android/src/com/prashantroy/musehands/HandsAccessibilityService.java`
- `android/src/com/prashantroy/musehands/AppPolicy.java`
- `android/src/com/prashantroy/musehands/SeedMigration.java`
- `android/src/com/prashantroy/musehands/Redactor.java`
- `android/src/com/prashantroy/musehands/TreePruner.java`
- `android/src/com/prashantroy/musehands/Consequential.java`
- `android/src/com/prashantroy/musehands/Phase2Policy.java`
- `android/src/com/prashantroy/musehands/ConnectionPolicy.java`
- `android/src/com/prashantroy/musehands/BootReceiver.java`
- `android/src/com/prashantroy/musehands/WakeController.java`
- `android/src/com/prashantroy/musehands/WakeActivity.java`
- `tests/java/Phase2Test.java`
- `android/res/xml/accessibility_service_config.xml`
- `android/res/xml/data_extraction_rules.xml`
- `tests/java/Phase1Test.java`
- `android/libs/bcprov-jdk18on-1.78.1.jar`
- `helper/s22ctl.py`
- `helper/mock_server.py`
- `tests/java/PolicyTest.java`
- `tests/java/ServerLifecycleTest.java`
- `tests/java/ReplayGateTest.java`
- `tests/test_replay_sql.py`
- `tests/test_helper.py`
- `build.sh`
- `DESIGN.md`
- `gemini-review.md`, `gemini-challenge.md`, `gemini-phase2-review.md`

Toolchain checksums:

- JDK tarball SHA256 `0b0ac5eab6db6abaec68c9913bcddb31321e5da411c45073d520d9c125e6f7b4`
- Android command-line tools zip SHA256 `2d2d50857e4eb553af5a6dc3ad507a17adf43d115264b1afc116f95c92e5e258`
- Platform 34 zip SHA1 `1f2e9478d6a7601425ceaa553311dc43191f103d`
- Build-tools 34 zip SHA1 `d6d58e0c6925a9e4d9a541e84cd1f405c2f9d2a9`

Northern app flow verified 24 Dec 2026: Book tab, swipe tabs to Squash Courts, Courts 4/5/6, 40 or 60 minute service, Continue, date strip, court availability ranges, tap court, select start time in 20-minute increments, Summary shows Court Access (Annual), free cancellation deadline, Confirm booking button. Stopped before Confirm. Availability that day: Court 4 and 6 from 11:00, Court 5 from 11:40, all to 13:40.
