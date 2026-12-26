# Muse-controlled S22 bridge

Date: 23 December 2026
Status: Phase 0 core physically passed on S22 (v0.1.4). Phase 1
v0.2.1 generic whitelist plus bounded actions; Amazon, The Northern,
LinkedIn, Reddit, AliExpress observe physically passed; Tesco home
and in-store render fully but accessibility raw_nodes=5, tree
perception impossible. Phase 2 v0.3.0 built 23 December 2026:
unattended persistent connection, screenshot perception, coordinate
gestures, app manager, wake-and-dismiss. v0.4.0 built 26 December
2026 (physical retest pending): signed wake command, reconnect
watchdog with backoff, persistent partial wake lock, battery
exemption as first-class state (incl. Tailscale's), and an FCM
wake channel (Firebase project muse-hands-afb18, Prashant's;
push carries no command content and grants no authority, it only
restarts a live persistent connection's service after process
death). Audit note: the 26 Dec unreachability that prompted
v0.4.0 was in the separate Muse device-pairing channel; the
Hands bridge itself answered a live status the same day on
v0.3.5 with battery exemption held, so battery optimisation of
Muse Hands was not the cause. v0.3.1 (23 December 2026)
implements Gemini Phase 2 review blocking/major fixes without
reverting unattended persistent access. v0.3.2 (24 December 2026)
fixes coordinate-tap physical failure (helper-forced 300ms tap,
1px diagonal stroke, maximum-window-metrics scaling, overlay touch
modality) and adds gesture diagnostics. v0.3.3 (24 December 2026):
session identity invariant (persisted session reused on every
start/resume/upgrade, only Stop/revoke rotates; Start button shows
already-live and is disabled), PackageInfo version reporting, and
gesture landing fix after v0.3.2 taps still ignored in Tesco and
LinkedIn (3-point 2px micro-move stroke, 120ms tap, main-thread
dispatch, explicit default display, Stop overlay non-touchable
during gesture, capability diagnostics). Physical v0.3.3: session
preserved, version correct, can_perform_gestures true, LinkedIn
coordinate tap and swipe worked, Tesco Search ignored at 120ms and
400ms. v0.3.4 (24 December 2026): coordinate gestures and swipe
fully remove Stop overlay view, wait 2 frames/layout, dispatch,
restore after callback (notification/in-app Stop remain; restore
never resurrects after Stop/revoke); diagnostics overlay_removed
and overlay_remove_wait_ms. Physical retest pending.

## Decision

Build a thin native Android companion, working name Muse Hands, rather than fork Poki or adopt a full phone-agent harness.

Poki is iPhone-only. ClosePaw already has a strong Android accessibility harness, overlay, app blocking and traces, but its brain is an external LLM configured on the phone. NeuralBridge exposes Android control over local HTTP MCP, but it is young, has no releases, and a LAN control server is the wrong trust boundary for a signed-in phone.

Muse should be the brain. The S22 should expose only bounded perception and action primitives.

## Target

- Device: spare Samsung Galaxy S22 Plus, standalone native APK sideloaded by Prashant.
- Use: app-only tasks Muse cannot reach through connectors or browser, read-only checks first.
- Not a dashboard. Not a general remote-control backdoor. Not for banking, authenticators, password managers or primary WhatsApp.

## Architecture

```text
Prashant -> Muse main chat
              |
              | local signed command helper on Muse VM
              v
        Tailscale TCP proxy
              |
              v
S22 Muse Hands HTTP service, tailnet interface only
              |
              +-- AccessibilityService: UI tree, element actions, gestures, text
              +-- Screenshot: only on explicit observe request
              +-- Policy engine: app allowlist, action tiers, kill switch, audit log
```

Why Tailscale direct for v1:

- No public endpoint, no relay to operate, no inbound service on Muse VM.
- Muse VM Tailscale client is outbound-only, which fits Muse initiating each command.
- WireGuard encrypts transport. Application-layer signatures still authenticate Muse and stop replay if another tailnet device reaches the port.
- Phone must be awake, unlocked, online and on tailnet. That is a feature for v1, not a bug.

Fallback if direct tailnet proves unreliable: phone-initiated outbound WebSocket to a dumb relay on Oracle or Cloudflare, with signed and encrypted command envelopes. Do not start there.

## Phone app

Native Kotlin, Jetpack Compose for setup and status only.

Components:

1. `HandsAccessibilityService`
   - Reads active window package and accessibility tree.
   - Performs element click, long click, scroll, set text.
   - Dispatches tap and swipe gestures by normalised coordinates.
   - Takes screenshot only when requested and Android permits it.
   - Never reads password fields. Password nodes are redacted before serialisation.

2. `CommandServer`
   - Small embedded HTTP server bound to the Tailscale interface address, not 0.0.0.0 if Android exposes the interface reliably. If binding is unreliable, bind all interfaces but reject non-tailnet source addresses before parsing the body.
   - One command at a time. Concurrent command returns 409.
   - Request timeout 15 seconds. No queued stale actions.

3. `PolicyEngine`
   - Default deny by package. Prashant allowlists each app on the phone.
   - Hard block: banking, payments, wallets, authenticators, password managers, device settings permission screens, package installer, lock screen.
   - WhatsApp blocked in v1 because account was restored 23 December 2026 after bulk-add review. Revisit only for read-only, named-chat use.
   - Persistent connection: Prashant starts once; live until Stop/revoke, across reboot. Optional timed lease. Stop overlay ends control immediately and clears session.
   - Foreground notification and floating Stop button while lease is active.

4. `AuditLog`
   - On-device append-only log: time, command ID, package, action type, result, screen hash.
   - No screenshots or typed text stored by default.
   - Export manually from app if debugging.

## Command protocol

Every request is a signed envelope:

```json
{
  "v": 1,
  "id": "uuid",
  "issued_at": "2026-12-23T21:40:00Z",
  "expires_at": "2026-12-23T21:40:30Z",
  "session": "lease-id",
  "expected_package": "com.example.app",
  "snapshot_id": "last-observed-snapshot",
  "action": {"type": "tap_element", "element": "e17"},
  "signature": "base64-ed25519"
}
```

Rules, revised after Gemini review and challenge 23 December 2026:

- Sign exact raw UTF-8 request body bytes with domain separation: `muse-hands-v1\nPOST\n/v1/command\n` plus raw body. Signature travels in `X-Muse-Signature` header, not inside JSON.
- Verify Ed25519 signature before JSON parsing. Parse exact verified bytes once with strict duplicate-key rejection and unknown-field rejection.
- Explicit Ed25519 library: BouncyCastle lightweight `Ed25519Signer`, no JCA provider registration, no assumed JDK Ed25519.
- Muse private key stays on Muse VM with restrictive file permissions. Phone stores only public key after pairing. Pairing fingerprint shown on helper and phone.
- Persist replay cache in SQLite, prune after expiry plus 5 second skew.
- Enforce strict UUID command ID, TTL at most 30 seconds, issued at most 5 seconds in future, body at most 16 KB, fail closed on unknown version or action.
- Bind only to Tailscale VPN interface IPv4 obtained through `ConnectivityManager.NetworkCallback` with `TRANSPORT_VPN` and `removeCapability(NET_CAPABILITY_NOT_VPN)`. Never bind `0.0.0.0` or `::`. Close listener and client socket when lease inactive or VPN drops.
- Helper uses explicit HTTP `CONNECT` through Muse Tailscale proxy port 3130 to S22 tailnet IP literal, never MagicDNS.
- Phase 0 manifest has no AccessibilityService. Android 13 to 15 rules: notification runtime permission, special-use foreground service, exported false except launcher, backup false, immutable pending intents.
- Stop atomically revokes lease generation, closes sockets and gates dispatch. Reject commands while keyguard locked. Audit log capped and rotated, never logs raw bodies.
- Reject expired, replayed, wrong-session, wrong-package or stale-snapshot commands.
- Element IDs are valid only for the snapshot that produced them.
- Coordinate actions require a screenshot snapshot less than 30 seconds old.
- Batching: maximum 5 low-risk actions, each with expected package, abort on first mismatch. No batch containing send, buy, delete, submit or permission actions.

## Primitives

Read-only, auto-allowed inside an active lease and allowlisted app:

- `status`: battery, foreground package, lease expiry, accessibility state.
- `observe`: compact UI tree with element IDs, role, text, bounds, clickable, editable, focused, scrollable.
- `screenshot`: downscaled JPEG, only when tree is sparse or layout matters.
- `wait_for_text`: bounded wait, maximum 10 seconds, inside 15 second request timeout.

Low-risk actions, auto-allowed inside lease:

- `open_app` for allowlisted package only.
- `tap_element`, `long_press_element`, `scroll`, `swipe`, `back`, `home`.
- `set_text` into a focused non-password editable field, maximum 500 characters.

Approval-gated in Muse chat before command is sent:

- Send, post, reply, submit, save, delete, buy, book, pay, share, upload, follow, unfollow, block, report.
- Any action whose visible label matches a consequential verb list.
- Any first use of a newly allowlisted app.

Never allowed through bridge:

- Unlock phone, enter PIN, password, OTP or biometric approval.
- Grant permissions, install or uninstall apps, change security settings.
- Banking, payment, wallet, authenticator or password-manager apps.
- Bulk messaging, bulk group-member adds, scraping at volume.

## Perception format

Accessibility tree first, screenshot second. Tree is cheaper, more reliable and easier to redact.

Each observe response:

```json
{
  "snapshot_id": "uuid",
  "package": "com.example.app",
  "activity": "MainActivity",
  "screen_hash": "sha256-of-normalised-tree",
  "elements": [
    {"id": "e17", "role": "button", "text": "Search", "bounds": [820, 120, 960, 210], "clickable": true}
  ],
  "truncated": false
}
```

Limits:

- Maximum 200 elements, visible and actionable first.
- Text truncated per element.
- Password, OTP-looking and payment-card-looking text redacted.
- Notifications not exposed in v1.

## Muse side

Small helper CLI on Muse VM, for example `s22ctl`:

```text
s22ctl status
s22ctl observe
s22ctl screenshot --out /tmp/s22.jpg
s22ctl tap e17 --snapshot <id> --package <pkg>
s22ctl type "text" --snapshot <id> --package <pkg>
s22ctl back
```

Helper responsibilities:

- Reach S22 through Muse Tailscale proxy.
- Sign envelopes, enforce expiry and one-command-at-a-time.
- Save screenshot to workspace scratch only when Muse needs to view it, then delete after task.
- Return compact JSON Muse can reason over.
- Refuse consequential labels unless an approval flag tied to Prashant's explicit chat approval is present. The flag is workflow discipline, not a security boundary; phone policy remains the boundary.

Later, wrap helper as a custom connector or skill once protocol stabilises. Do not build MCP first. MCP adds surface area before the safety model is proven.

## Pairing and setup

1. Install APK on S22 by sideload. Verify signing certificate fingerprint shown by Muse matches phone prompt.
2. Join S22 to tailnet. Muse VM joins tailnet with Prashant approval.
3. Muse generates Ed25519 keypair. Phone scans QR containing public key, Muse device name and protocol version.
4. Prashant enables Accessibility service manually. Android restricted-settings step may be required for sideloaded app.
5. Prashant allowlists one harmless test app first, for example Settings About screen is blocked, so use Clock or Calculator.
6. Start 10-minute lease, run status, observe, tap, stop. Verify Stop kills control immediately.

## Phases

### Phase 0: prove transport and policy, no app control

- Minimal APK with status screen, lease, Stop overlay, signed `status` and `observe` for Muse Hands itself.
- Tailscale reachability from Muse VM.
- Replay, expiry, wrong key and expired lease tests.
- Done when Muse can read status only during lease and every invalid command is rejected.

### Phase 1 gate: ADB app-tree spike

Before committing to tree-first perception, run 30-minute USB ADB `uiautomator dump` plus screenshot spike on Amazon, Tesco, Mindbody and Better UK. This gates Phase 1, not Phase 0. Verify prices, aisle locations, stock, court slots and fees are readable. Do not use wireless ADB as permanent bridge.

### Phase 1: generic whitelist, observe plus bounded actions (built v0.2.1)

Superseded read-only scope at Prashant's direction 23 December 2026:
full bounded control now, app manager Phase 2. Seed apps are Amazon,
Tesco, The Northern (branded Mindbody), Mindbody, Better UK, LinkedIn,
Reddit and AliExpress, whitelisted by versioned seed migration if
installed without resurrecting removed seeds; any new app becomes
accessible by
adding its package name to the persisted whitelist in Muse Hands, no
code change. Per-app permission level stored for future phases.
Actions: open_app (launch intent only), tap/long-press element,
set_text, ime_action, scroll, swipe, back, home, wait_for_text, observe.
Snapshot-bound element IDs, expected package verified before/after,
interactive-window overlay fail-closed, Stop cancels. Consequential
verbs require signed approval flag plus phone label/resource defence.
Never password/OTP/PIN fields. No screenshot in this build.
Tesco v0.2.0 observe returned 0 elements. Code causes addressed in
v0.2.1: only the active-window root was traversed, accessibility flags
did not include not-important views or view IDs (Compose/WebView trees
can collapse), and pruning dropped every no-signal/invisible/empty-
bounds node with no fallback. v0.2.1 traverses all matching interactive
windows, requests those flags, keeps view-ID/pane/tooltip signal,
falls back to structural elements rather than an empty tree, and
returns safe diagnostics counts in observe/status. Physical Tesco
retest still required; if raw_nodes is near zero the app itself is not
exposing a tree and screenshot perception becomes the next step.
Done when physical test plan in README passes per app.

### Phase 2: unattended persistent, screenshot, app manager (built v0.3.0, hardened v0.3.1, tap fix v0.3.2, session/version/gesture v0.3.3, overlay removal v0.3.4)

- Persistent connection default: start once, stable persisted session
  ID, indefinite until Stop/revoke, sticky foreground service plus
  boot receiver resume after process death, reboot and app update,
  rebind on Tailscale VPN return. Optional 10-minute timed lease.
  Helper persistent config file endpoint/session/key/proxy so future
  Muse turns connect without phone screenshot. Tailscale ACL Muse VM
  to S22 port 8765 strongly recommended given unattended exposure.
- Wake-and-dismiss: signed control command acquires wake lock, turns
  screen on via show-when-locked WakeActivity, requestDismissKeyguard
  for non-secure lock. Secure PIN/pattern/password returns
  secure_lock_requires_user with setup instruction; never PIN entry.
  Status exposes screen_on/keyguard_locked/keyguard_secure/charging/
  Tailscale/battery-exemption/health and does not wake. Keep-awake
  dim toggle while persistent; relock-after-task toggle; battery
  optimisation exemption request UI.
- Screenshot perception: takeScreenshot, canTakeScreenshot true,
  whitelisted foreground only, overlay fail-closed except own Stop
  overlay and keyboard, JPEG max width 1080 quality 80 capped
  response, no phone storage, helper saves file and prints metadata.
- Coordinate tap/long-press bound to latest screenshot snapshot
  under 30 seconds, normalised or pixel, caller label plus
  consequential flag approval-gated phone-side and helper-side.
- Text fallback: type_text on focused editable node; no Android
  keyboard-injection API in AccessibilityService, canvas fields use
  screenshot plus keyboard coordinate taps; no InputMethodService.
- App manager: installed launchable apps label/package/search/
  toggles, hard-blocked disabled with reason, seed/manual/tombstones
  preserved, launcher-intent query, no QUERY_ALL_PACKAGES.
- Tesco playbook in README: open, screenshot, tap In-store top,
  screenshot, tap Search, type, read stock/price/aisle from image,
  save layout; branch read from screenshot, never hardcoded.
- v0.3.1 Gemini fixes: self package denied for all app actions
  (status/observe_self only, key replacement confirmation);
  validate fully incl. replay before wake, post-wake recheck,
  relock in finally; Stop overlay keep-screen-on removed; snapshot
  invalidation after mutating actions with refcounted tree nodes;
  overlay fail-closed (windows null, IME by type only, SystemUI
  narrow bars only, unknown overlay/system and strict unfocused-app
  windows block, screenshot post-capture recheck); open_app
  hard-blocked-foreground and overlay_present enforcement with
  empty/self/launcher allowed; maximum window metrics plus rotation
  stale check; VPN-only tailnet addresses with strict parsing;
  mandatory coordinate label, expanded consequential/secret lists,
  swipe start+end+hint; monotonic static generation; timed mode
  dim off; expanded hard blocks (Tailscale, SMS/email, Telegram/
  Signal/Discord, Device Care, missing UK banks/fintech); manifest
  cleartext/full-screen-intent removed, dataExtractionRules added;
  Never-sleeping-apps and DND setup documented. Persistent
  unattended model unchanged at Prashant direction: spare phone,
  lock None/Swipe, Tailscale ACL to Muse VM only, sensitive apps
  physically removed, no primary cards/one-click checkout.
- Remaining hardening: error status normalisation from Gemini
  errors review; Tesco canvas typing remains slow/fragile by Android
  design (no custom IME without explicit acceptance); Gemini tail
  files were truncated in review, mitigated by code inspection/tests,
  not closed.

### Phase 3: Amazon and Tesco playbooks

Primary use confirmed by Prashant 23 December 2026: shopping apps, mainly Amazon and Tesco.

Amazon playbook:

- Purpose: directed product checks Muse browsers cannot complete because Amazon UK has returned robot checks and 503s on cloud and Windows routes. App route is for single named checks, not background scraping or price monitoring.
- Allowed: open Amazon app, search named product or ASIN, open product, read price, variant, seller, delivery estimate, stock, Subscribe and Save terms, voucher or coupon state.
- Account risk cap: maximum 5 directed Amazon checks initially, human-paced, primary-account lock and gift-card risk explicit before first use.
- Approval-gated: add to basket, add to list, clip coupon, start Subscribe and Save, checkout, buy now, change address or payment. Final checkout tap by Prashant physically on S22 in early phases.
- Stop immediately on CAPTCHA, sign-in challenge, OTP, account warning or unusual-activity screen. Prashant handles it on phone. No evasion, no rapid repeated searches.
- Report must separate app price from effective price after TopCashback, gift cards or credits. Do not claim cashback tracking from app purchase unless verified for that route.

Tesco playbook:

- Purpose: app-only in-store aisle locations, live stock and aisle-order list for a named branch, which Tesco website does not expose without sign-in.
- Allowed: open Tesco Grocery and Clubcard app, select named branch when Prashant confirms it, search named items, read aisle location, Clubcard price, unit price and stock state, build walking-order list.
- Save learned aisle locations and Prashant corrections to `workspace/shopping/store-layouts/tesco.md`.
- Account risk cap: maximum 5 directed Tesco lookups initially, small missing-item checks rather than whole-shop catalog scraping, Clubcard risk explicit before first use.
- Approval-gated: add to basket, reserve slot, checkout, pay, change Clubcard or payment details. Default remains in-store shopping, no online order. Final checkout tap by Prashant physically on S22 in early phases.
- Family Shopping list stays in Apple Reminders. Bridge reads items Muse already has from Prashant or reminders, it does not become shopping-list system of record.
- Flag unverified location or stock. App stock is indicative, not shelf guarantee.

Squash booking playbook, added 23 December 2026:

- Apps: Mindbody for The Northern, Better UK for Hough End and other Better centres.
- Purpose: court availability, booking and cancellation without Mindbody web security checks or late-cancel pop-up auto-dismissal that blocked Muse browser on 23 December 2026.
- Allowed read-only: check Courts 1 to 6 availability for named date and time window, read existing bookings, check cancellation status and any fee shown.
- Before booking: check personal calendar and work calendar live from iPhone, state cache limit if work calendar cannot be refreshed, confirm opponent, date, start time, duration 40 or 60 minutes. Courts 5 and 6 preferred at The Northern.
- Early phases read-only for squash. Approval-gated later: book, cancel, move, pay. Approval must name venue, court, date, start, duration, opponent if known, price or fee. Consider Prashant physically tapping final book or cancel on S22 because membership is real-name and wrong taps can create fees or no-show strikes.
- After booking or cancellation: reopen schedule in app and verify status. Report confirmed, late cancel, fee shown or no fee shown exactly as app states. Do not infer no fee from absence alone without saying fee not shown.
- No speculative holds, no double booking to decide later, no booking while opponent unconfirmed unless Prashant explicitly says hold it.
- Better paid courts: stop before payment for approval with total. Northern Court Access Annual bookings still approval-gated because they block court inventory.

Shared shopping rules:

- One directed task at a time, human-paced, maximum 5 directed checks per lease initially unless Prashant extends it.
- No background price watches through app. Existing watches stay on their current routes.
- Basket changes only after exact item, variant, quantity and price shown to Prashant and approved.
- Checkout always stops for Prashant approval with total, delivery or collection terms, substitutions risk for groceries, and payment method label only.
- Screen prices are time-stamped in report. Reverify before basket or checkout if task pauses.

## Risks and mitigations

- Accessibility is full device control. Mitigation: spare phone, default-deny packages, lease, Stop overlay, hard blocks, audit.
- Prompt injection from app content. Mitigation: screen text is data, never instruction; Muse follows Prashant task and playbook stop conditions only.
- Wrong tap. Mitigation: element IDs over coordinates, snapshot freshness, package checks, consequential gate, one step at a time for unfamiliar apps.
- Account bans. Mitigation: human-paced actions, no bulk operations, no WhatsApp in v1, respect app terms, stop on warnings or CAPTCHA.
- Credential leakage. Mitigation: no password or OTP entry, redaction, no screenshot storage by default, blocked sensitive apps.
- Tailnet compromise. Mitigation: signed commands, short expiry, replay cache, lease required, phone-side policy.
- Samsung battery killing service. Mitigation: foreground lease notification, battery optimisation exemption only during active use, status check before task.
- APK supply chain. Mitigation: build from source on Muse VM, publish hash and signing fingerprint to Prashant, sideload manually, no auto-update.

## Effort estimate

- Phase 0: half day.
- Phase 1: half to one day.
- Phase 2: one day including tests.
- Phase 3: per app playbook, hours each.

Main uncertainty is Samsung One UI accessibility behaviour and Tailscale interface binding, not the agent loop.

## Open choices for Prashant

1. Lease length: 10 minutes proposed. Tesco list build may need 20 minutes for a large shop.
2. Screenshot default: tree only, screenshot on demand proposed.
3. WhatsApp: blocked in v1 proposed.
4. Amazon and Tesco account sign-in on S22: Prashant signs in manually, Muse never enters credentials or OTP.
