# Detector request flow: design review and proposal

Status: implemented (the flow is "Request support for a detector", `app/.../ui/detectoradd/DetectorRequest*.kt`). This note is the design record: section 1 describes the state before the change, and the task table names files as planned (`DetectorGuideScreen`, `DetectorGuideRoute` and `DetectorGuideSupportCheck` became `DetectorRequestScreen`, `DetectorRequestRoute` and `DetectorRequestSupportCheck`).

## 1. Current state

### 1.1 Entry points

| # | Where | Label | Behaviour | Code |
|---|---|---|---|---|
| 1 | Settings > Detector (two places: "add_detector" group and "Connection" group) | "Add detector support" + "Guided connection, observations and a report for the developer" | Opens the 5-step guide (Route.DetectorGuide) | `feature/settings/.../DeviceScreen.kt` (device_add_detector), `AppRoot.kt` |
| 2 | Diagnostics screen (developer mode only) | FAB "Add detector support" | Same guide | `DiagnosticsRoute.kt` (open_detector_guide) |
| 3 | Settings > Help and feedback (root and About) | "Request support for a detector" | Opens the GitHub detector-request form in the browser, prefilled with the connected detector's model/firmware/transport only | `FeedbackSection.kt`, `FeedbackLinks.kt` |
| 4 | Guide step 5 (report) | "Request support on GitHub" + hint "attach the report you just created" | Opens the same form, prefilled with vendor + model. Does NOT save or attach anything; the ZIP lives in the app's private export dir and the user must go back to "Share report" first | `DetectorGuideRoute.kt` onRequestSupport |
| 5 | Connect sheet, Bluetooth scan with no result | "Detector not found? Tell us on GitHub" | Opens the BUG form (`openBugForm`), not the detector form | `ConnectFlow.kt:633`, `GitHubHelpLink` |
| 6 | Detector pickers | "Experimental" badge + tooltip "not yet verified on real hardware" | Informational; dead end (no link to the guide or "report that it works") | `ConnectFlow.kt:1334`, `DeviceScreen.kt:530` |
| 7 | GitHub form `detector-request.yml` | fields: detector, transport (multi), links, data, capture, checkbox | Free text; prefill only `detector` | `.github/ISSUE_TEMPLATE/detector-request.yml`, `GitHubIssues.kt` |
| 8 | Docs | `docs/drivers/ADDING_A_DETECTOR.md` section 1 "Collect the facts first" (table of 12 areas), README "Experimental" note, `CONTRIBUTING.md` | Contributor-facing; no mention of the in-app guide or a capture ZIP format | docs |

### 1.2 What the guide actually does (steps)

1. Driver: pick a registered driver, a saved custom config, or "New detector - manual setup" (driver id, transport, BLE/SPP address typed by hand, USB vid/pid hex, LAN host/port/URL, audio id, JSON).
2. Connect: opens the normal Connect sheet or connects with the manual config. Uses the same session as the rest of the app (no second hardware connection).
3. Observe: live cps / dose rate / device events, bounded (2000 readings, 500 events).
4. Actions: "rock", custom, settings snapshot, alarms, spectrum, locator, display; before/after snapshot + free note.
5. Report: builds a redacted ZIP (manifest, README, notes, readings, events, observations, settings, app-settings, diagnostics, logs) in the export dir; share sheet; "Request support on GitHub"; "Start another".

### 1.3 Data gathered vs. redacted today

| Item | Collected | Redaction in ZIP |
|---|---|---|
| Driver id/name, transport, capabilities | yes (manifest) | none needed |
| Identity vendor/model | yes | text-redacted; serial -> per-install hash |
| Target (BLE/SPP address, USB id, LAN host) | yes | `DiagnosticsLogic.target` + redactor (hashed) |
| Readings, events, observations, logs | yes (bounded) | redactor (MAC, IP, serial, email, phone field, coords) |
| Settings snapshot, app settings | optional | serial excluded, redactor |
| User notes | yes | redacted, but free text can still carry personal info |
| Phone GPS, photos | no | n/a |
| BLE advertisement (name, service UUIDs, manufacturer data), GATT services/characteristics, MTU | **no** | n/a |
| USB descriptors (vid/pid, interfaces, strings) | **no** (only the typed vid/pid) | n/a |
| Raw frames/notifications (hex) | **no**, although the intro string promises "raw signals and raw packets" | n/a |
| LAN probe (mDNS TXT, HTTP body sample) | **no** | n/a |

### 1.4 What happens at the end

A ZIP in the private export dir, shared via Android's share sheet (mail, Drive, etc.). There is no link to the GitHub issue, no copy to Downloads (the bug-report flow has `GitHubReportFlow` that does this, the guide does not use it), no filename in the prefilled form, no "what happens next".

## 2. Problems found

| Sev | Problem |
|---|---|
| Critical | **The guide cannot capture an unsupported detector.** It needs an existing driver or a hand-typed custom config; the BLE scanner (`DetectorScanner.scan`) only emits devices a registered driver matches (`drivers.found`). So a new BLE detector never even appears, and the guide records only parsed readings, never advertisement, GATT table or raw bytes. The "raw packets" promise is false. The report is useful for a driver that is already half-working, not for the main case "my detector is unknown". |
| High | Two entry points with two names and two behaviours for one intent: "Add detector support" (guide; Settings > Detector) vs "Request support for a detector" (browser form; Help and feedback). A user cannot tell which to use. |
| High | Report step "Request support on GitHub" does not hand over the ZIP: no Downloads save, no attach instructions, prefill is vendor+model only. The bug-report flow (ZIP to Downloads, checklist dialog, "Open GitHub") already exists and is not reused. |
| High | The BLE no-result link opens the *bug* form, not the detector form, and carries no scan facts. |
| High | A maintainer cannot turn the ZIP into a driver quickly: no hex frames, no GATT table, no fixture format, no tool. `ADDING_A_DETECTOR.md` asks for an nRF Connect log the user must produce elsewhere. |
| Medium | Guide is hidden in plain sight: the Diagnostics entry needs developer mode, the intro says "Development and support tool"; the guide's step 1 is jargon ("driver id", "Custom JSON"). |
| Medium | "Experimental" badge is a dead end; no "it works for me" feedback loop and no check "already supported / experimental" before requesting. |
| Medium | Form: `capture` is a required free-text field asking "Can you test?" (conflates ownership and capture); transport dropdown labels differ from the bug form's `TRANSPORT_OPTIONS` (so no prefill of transport); no firmware, no ZIP-attached field, no capabilities field; no duplicate search link. |
| Medium | Privacy: user notes are free text and are not scanned by the user before sharing; no review screen shows exactly what will be shared; the ZIP goes through the share sheet to arbitrary apps. |
| Low | README/docs never mention the guide or the ZIP; `detector-request` label setup is documented only in GITHUB_SETUP.md. Report ZIP schema (`fieldtick.detector-guide-report` v1) is undocumented. |
| Low | Two Settings rows for the same action in one screen file (duplicated `device_add_detector`). Accessibility of steps: step chips not verified for TalkBack order. |

## 3. Proposal: one flow, one name

Name everywhere: **"Request support for a detector"** (cs "Požádat o podporu detektoru", sk "Požiadať o podporu detektora"). "Add detector support" and "Request support on GitHub" disappear. The browser form is the last step of the flow, not a separate entry.

Entry points after the change (all open the same flow, optionally with context):
- Settings > Detector (one row), Settings > Help and feedback, About, Connect sheet scan-empty state ("My detector is not listed" -> flow at step 1 with BLE scan in "show everything" mode), detector picker footer ("Detector missing? Request support"), Experimental badge sheet ("Try it, or tell us if it works" -> flow in "report on experimental driver" mode), Diagnostics (developer-only shortcut removed or kept as alias).
- Developer-mode only: the current manual driver/custom-JSON setup moves to "Advanced" inside step 2.

### 3.1 Steps

1. **Check first.** Pick transport (Bluetooth LE, Bluetooth classic, USB, LAN, audio, "not sure"). Short text: name or model typed by the user is matched against supported + experimental drivers (README list/`DriverRegistry`); if found: "FieldTick already supports X. Experimental drivers: turn on Settings > Diagnostics > Detectors > Experimental detectors" with buttons "Connect it" / "It still doesn't work (report a bug)" / "Continue anyway".
2. **Find the detector.** Scan in *unfiltered* mode (new `DetectorScanner.scanAll()` that emits every advertiser with raw advertisement, flagged "known driver" or "unknown"), or USB attach list (all devices with descriptors), or LAN mDNS list / host:port, or audio inputs. The user taps their device. Consent card (see 3.3) shown before the first connection.
3. **Automatic capture (about 30 s).** Show progress with plain-language steps: advertisement, connecting, services/characteristics table, reading device information (0x180A), subscribing to every notify/indicate characteristic and recording raw hex with timestamps (never writing to the device), USB descriptors + a passive read, LAN: mDNS TXT and one GET/HEAD to `/`. Strictly read-only: no writes, no commands. Cancellable; fallback "could not connect" still produces a partial capture (advertisement only is already valuable).
4. **Guided interactions (optional, skippable).** Reuse the existing action list as prompts, now also tagging the raw capture with markers: "Press the button", "Change mode", "Hold a source or rock next to it", "Reset the dose"; each adds a timestamped marker with an optional note. Wording is device-agnostic and glove-friendly (large buttons, one task per screen, timer, haptic cue).
5. **Review exactly what will be shared.** Tabbed preview of every ZIP file with redactions highlighted, a size, and checkboxes per group (raw frames, notes, app settings). Note field warns "do not write names or places". A "What is NOT included" list.
6. **Report on GitHub.** One button: saves the ZIP to Downloads (reuse `GitHubReportFlow`/MediaStore), then opens the prefilled detector-request form; dialog explains attaching. Alternative buttons: "Share elsewhere", "Save for later" (offline path; stored in the app and listed under the flow's start page with "Send now" when online), "Copy summary" (markdown block with the facts, for pasting if the URL is too long).
7. **What happens next.** Screen: 1) create the GitHub issue and attach the ZIP; 2) the maintainer reads it, drivers are written when a capture plus a tester exists; 3) you will be asked to test a build; "Open issues for this model" (search link prefilled with the model name, for duplicate detection); "Add a comment to an existing issue instead" when a match is shown.

### 3.2 Wireframes (en)

```
+-------------------------------------+      +-------------------------------------+
| <  Request support for a detector   |      | <  Request support for a detector   |
|                                     |      |  2/6 Find your detector             |
|  Tell us which detector, we capture |      |  [ Scanning... everything nearby ]  |
|  how it talks, you send it for free |      |  o AtomFast 1234   (unknown)  -61dB |
|  No account data leaves the phone   |      |  o Radiacode 1x    (supported)      |
|  until you press the GitHub button. |      |  o (no name)       (unknown)  -80dB |
|                                     |      |  Not in the list?  [Enter by hand]  |
|  How does it connect?               |      |                                     |
|  (Bluetooth LE)(Bluetooth)(USB)     |      |  [  Continue  ]                     |
|  (Wi-Fi/LAN)(Audio jack)(Not sure)  |      +-------------------------------------+
|  Name or model (optional)  [______] |
|  [  Continue  ]                     |      +-------------------------------------+
+-------------------------------------+      |  5/6 Review what will be shared     |
                                             |  [Overview][Frames][Notes][Settings]|
+-------------------------------------+      |  Detector: Example EX-100 fw 1.2    |
|  3/6 Capturing   [=======>   ] 18 s |      |  Transport: Bluetooth LE            |
|  v Advertisement   v Services (4)   |      |  Capabilities seen: count rate...   |
|  v Device info     > Listening...   |      |  Frames: 212 (hex, timestamped)     |
|  Read-only: nothing is sent to the  |      |  Removed: address, serial -> codes  |
|  detector.        [Cancel] [Skip]   |      |  [x] raw frames [x] notes           |
+-------------------------------------+      |  [ Report on GitHub ] [ Save ]      |
                                             +-------------------------------------+
```

### 3.3 Copy (en, with cs/sk notes)

- Consent: "FieldTick will connect to your detector and listen. It sends no commands. It records the Bluetooth name, services, firmware text and raw data frames. Serial numbers and addresses are replaced by codes. Nothing leaves your phone until you press Report on GitHub." cs/sk: formal "vy"; keep "kódy/kódy", "surová data / nespracované rámce"; avoid the English "frame" untranslated ("rámec"). Technical terms (GATT, UUID) stay in English.
- Already supported: "This looks like X, which FieldTick already supports (Experimental). Turn on Experimental detectors or connect it from the Connect screen." cs: "Vypadá to na X, který FieldTick už podporuje (Experimentální)."
- Next steps: "After you create the issue, we read the capture and, if the protocol is clear, write a driver and ask you to test it."
- All strings to en/cs/sk; plurals for frame counts; no hard-coded titles like the current "Detector not found by Bluetooth scan".

### 3.4 Data and privacy table

| Collected | Redacted | Shared |
|---|---|---|
| BLE name, service UUIDs, manufacturer id + payload | MAC removed; payload bytes that equal the address/serial hashed (`DebugRedactor`); name kept but user-visible and removable | ZIP only |
| GATT table, characteristic properties, MTU | none needed | ZIP |
| Device Information strings (model, firmware, hardware) | serial/"SN" fields -> code | ZIP + form prefill (model, firmware) |
| Raw notification hex + timestamps | known serial/ASCII-address patterns in payload flagged and masked (hex-aware redactor, new) | ZIP, user may untick |
| USB descriptors (vid/pid, class, strings) | serial string -> code | ZIP + form prefill |
| LAN: mDNS TXT, HTTP sample | IP/host -> code; body size-capped | ZIP |
| Readings, events, logs | existing | ZIP |
| User notes | existing; user reviews in step 5 | ZIP |
| Phone GPS, photos, names | never collected | no |
| Capabilities guess (from the parsed profile or "unknown") | none | form prefill |

"No data collected" in PRIVACY*.md stays true: sharing is user-initiated, passes through the user's browser to GitHub; update the three PRIVACY files to name the capture and the review step.

### 3.5 Play policy

`BLUETOOTH_SCAN` is already `neverForLocation` and rationale is in `docs/permissions.rationale.json`; the unfiltered scan must be reachable only after the consent screen and the rationale text must state "to list nearby Bluetooth devices so you can pick your detector". No new permissions. Scan is stopped on leaving the screen.

### 3.6 GitHub form changes (`detector-request.yml`)

- Keep id `detector`; add ids `firmware`, `capabilities` (textarea, prefilled), `capture_zip` dropdown ("Yes, attached below" / "No, I can create one later"), `tester` (dropdown: I own it and can test / can lend / not owner).
- Align the `transport` options with `TRANSPORT_OPTIONS` so it can be prefilled (add a detector-specific list in `GitHubIssues` and extend `IssueFormsContractTest`).
- Make `capture` optional and rename to "Can you test a driver on the real device?" (keep the single question); add a markdown block "Search existing issues: [model]" (the app also shows the link) and a note about attaching the ZIP (drag it into the box).
- Prefill `description` with a short fact block: transport, advertised name, service UUID list, USB vid:pid, "capture ZIP created by FieldTick vX". Values pass the existing `sanitise` which strips 6+ digit runs and MAC-like strings; vid:pid and UUIDs survive.
- Add label `needs-capture` via issue-form `labels` only when ZIP = yes (use a workflow; document in GITHUB_SETUP.md).

### 3.7 Contributor side

- Document the capture format (`fieldtick.detector-request-capture`, schema v2) in `docs/drivers/CAPTURE_FORMAT.md`: `manifest.json`, `advertisement.json`, `gatt.json`, `usb.json`, `lan.json`, `frames.jsonl` (`{t, dir, char|ep, hex}`), `markers.jsonl`, `notes.md`, `device-info.json`. v1 (current guide ZIP) remains parseable.
- Dev tool: Gradle task `:tools:capture-to-driver` (or a `tools/capture-to-driver` Kotlin/Python script, JVM so it reuses `:core:detector` framers) `-Pcapture=file.zip -Pname=ExampleEx100` generates: a module `core/detector-<name>` skeleton (build file, `GattProfile`/`UsbMatcher`/`AdvertisementMatcher` from gatt.json/usb.json, protocol object stub with a frame-boundary guess: sync byte, length field and checksum candidates found by statistical scan over `frames.jsonl`), a fixtures directory (`frames.jsonl` copied) and a fixture test replaying frames through the framer plus the `DetectorConformanceSuite` stub with the simulator TODOs. Output is a starting point, not a finished driver.
- Update `ADDING_A_DETECTOR.md` section 1: "If a user filed a request with a capture ZIP run ...", `CONTRIBUTING.md`, `docs/drivers/README.md`.
- Maintainer triage: label `detector-request`, `needs-capture`, `has-capture`; an issue-form note that PRs are welcome.

## 4. Implementation plan

| # | Task | Files | Tests |
|---|---|---|---|
| T1 | Rename + unify entry points; one row in Settings > Detector; Help and feedback row opens the flow; remove `guide_request_support*`, `guide_title`, `device_add_detector*` copy; update cs/sk and docs | `DeviceScreen.kt`, `FeedbackSection.kt`, `AppRoot.kt`, `DiagnosticsRoute.kt`, `strings_detector_guide.xml`, `strings_github.xml`, `strings_device.xml` (3 locales) | `DetectorGuideScreenTest`, `I18nResourcesTest`, feature/settings tests, Roborazzi re-record |
| T2 | Pre-check ("already supported / experimental") | new `DetectorGuideSupportCheck.kt` over `DriverRegistry` | unit tests with fake registry |
| T3 | Unfiltered discovery (`DetectorScanner.scanAll`, USB list with descriptors, LAN mDNS list) | `DetectorScanner.kt`, `TransportDiscovery.kt`, `ScanController.kt`, `DiscoveredEndpoint` | scanner mapping tests, `ConnectTransportWiringTest` |
| T4 | Raw capture engine, read-only: advertisement, GATT table, DIS, notifications, USB descriptors, LAN probe; hooks in `DetectorTransport` for raw frame tap | `core/detector` (tap interface), BLE/USB/LAN transports, new `DetectorCaptureRecorder` | loopback transport tests asserting no writes, bounded sizes |
| T5 | Capture ZIP v2 writer + hex-aware redactor + per-group opt-out; keep v1 reader | `DetectorGuideReportWriter.kt`, `DebugRedactor` | extend `DetectorGuideReportTest`, `DebugBundlePrivacyTest` (serial inside hex, ASCII, MAC bytes) |
| T6 | New step UI (6 steps, glove-friendly, TalkBack order, review/preview) replacing `DetectorGuideScreen` steps; manual driver/JSON setup to "Advanced" | `DetectorGuideScreen.kt`, `ViewModel`, `FlowLogic`, `Models` | ViewModel + screen tests, a11y smoke |
| T7 | Report-on-GitHub step reusing `GitHubReportFlow` (Downloads + dialog), offline "Save for later" list, "what happens next", duplicate-search link | `DetectorGuideRoute.kt`, `feedback/GitHubReportFlow`, `GitHubIssues.kt` | `GitHubIssuesTest` (detector prefill), `GitHubReportFlowTest` |
| T8 | Issue form changes + label workflow | `detector-request.yml`, `GitHubIssues.kt` (`DETECTOR` fields), `docs/GITHUB_SETUP.md` | `IssueFormsContractTest` |
| T9 | Other entry points: scan-empty state to flow (not the bug form), picker footer, Experimental badge sheet | `ConnectFlow.kt`, `DeviceScreen.kt`, designsystem badge | screen tests |
| T10 | Dev tool + capture format doc + docs updates + PRIVACY x3 | `tools/capture-to-driver`, `docs/drivers/CAPTURE_FORMAT.md`, `ADDING_A_DETECTOR.md`, `CONTRIBUTING.md`, README, PRIVACY*.md | tool golden test on a synthetic capture; `generateDocs checkDocs` |

Suggested order: T1+T8 (cheap, visible), T2, T7, then T3-T6 (the real capability), T9, T10. T3-T5 are the biggest and need a device (RC-110 can only serve as a regression, an unknown device is needed for real validation; the simulator can fake an "unknown" detector).

## 5. Open questions

1. Is raw read-only capture acceptable to you (subscribe to all notify characteristics)? A few devices react to a subscription; we never write.
2. Keep the old manual "driver id / JSON" setup under Advanced, or drop it?
3. Should the ZIP also be attachable inside the app? GitHub's API upload needs a login, so I assume no: Downloads + drag in browser.
4. Dev tool language: Kotlin JVM Gradle task (reuses framers) or a standalone Python script?
5. Should the flow be visible in the Play build without developer mode? I propose yes.
6. OK to use the existing bug-form link for the scan-empty case only when the user says the detector IS supported?
7. Retain captures locally for how long ("Save for later")?

## 6. Contracts (UI side, owner: detreq-ui; capture side: detreq-capture)

Decisions by the user (supersede section 5): one flow named "Request support for a detector"; the manual driver-id/JSON setup is removed (technical users file a GitHub issue); ZIP goes to Downloads and is dragged into the browser; visible in Play builds; scan-empty offers the bug form only when the user says the detector IS supported; "Save for later" keeps captures 30 days with a reminder before deletion.

The UI talks to the capture engine only through `app.fieldtick.ui.detectoradd.DetectorCapturePort` (file `DetectorRequestPorts.kt`, UI-owned). The capture side provides an implementation (adapter over `DetectorScanner.scanAll`, the raw-capture recorder and the ZIP v2 writer) and wires it in `DetectorRequestViewModel.factory`. Until then the UI runs against `FakeDetectorCapturePort`.

```kotlin
interface DetectorCapturePort {
    /** Cold flow: collecting starts an UNFILTERED discovery for [transport], cancelling stops it. Emits the full current list. */
    fun discover(transport: DetectorGuideTransport): Flow<List<RequestCandidate>>
    /** Cold flow: read-only capture (never writes to the device). Emits stages, ends with Finished or Failed. Cancelling stops it. */
    fun capture(candidate: RequestCandidate, listenSeconds: Int): Flow<CaptureProgress>
    /** Ends the running capture early: the flow from capture() then emits Finished with what was seen (the "Skip" button). */
    fun stopListening()
    /** Timestamped marker for the raw capture ("Pressed the button") - called from the guided-actions step. */
    fun mark(label: String, note: String)
    /** What would be shared, per group, AFTER redaction (preview text is already redacted). */
    suspend fun review(userNote: String): List<ReviewGroup>
    /** Writes the redacted ZIP (capture format v2) containing only [include]; returns the file/uri/name. */
    suspend fun writeZip(include: Set<CaptureGroup>, userNote: String): WrittenCapture
    fun reset()
}
```

Data types (all in `DetectorRequestPorts.kt`): `RequestCandidate(id, title, transport, known, driverName, signalDbm, detail)`, `CaptureProgress.Stage(stage)`/`Finished(facts)`/`Failed(reason, partial)`, `CaptureFacts(vendor, model, firmware, transport, capabilities: List<String>, advertisedName, serviceUuids, usbVidPid, frameCount)` (facts must never contain serial/MAC/IP/location), `CaptureGroup { ADVERTISEMENT, SERVICES, DEVICE_INFO, RAW_FRAMES, MARKERS, READINGS, LOGS, APP_SETTINGS, NOTES }`, `ReviewGroup(group, itemCount, sizeBytes, preview, removedSummary, optional)`, `WrittenCapture(uri, fileName, sizeBytes)`.

Form prefill ids (detector-request.yml, core/model `GitHubIssues`): `detector`, `transport` (TRANSPORT_OPTIONS), `firmware`, `capabilities`, `capture_zip` (ZIP_YES/ZIP_NO), `description`.

### 6.1 Capture-side contracts (owner: detreq-capture)

Pure JVM module `:core:capture` (package `app.fieldtick.capture`), plus Android adapters in `app/.../capture/`. The UI uses the capture engine only through `AndroidDetectorCapturePort`, which implements `DetectorCapturePort` and is registered as `DetectorCaptureEngine.factory` in `FieldTickApp.onCreate`.

**Discovered-endpoint model.** `DiscoveredCandidate(key, transport: CaptureTransport, title?, detail?, endpoint: DiscoveredEndpoint, rssi?, knownDriverId?, knownDriverName?, knownExperimental, firstSeenMs, lastSeenMs, rawAdvertisementHex?)`, built by `CandidateMapper.map(endpoint, registry)` and kept fresh by `CandidateList` (updates in place, stale rows drop after 20 s, unknown named devices first). `RequestCandidate` is the UI projection: `id = key` (in memory only), `detail` never contains an address. Android sources: `DetectorScanner.scanAll()` (BLE, unfiltered), bonded + discovered Classic BT, `UsbManager` list with interface descriptors, NSD browse. Discovery flows are cold: collecting starts, cancelling stops. `BLUETOOTH_SCAN` stays `neverForLocation`.

**Capture session.** `DetectorCaptureSession(scope, source: CaptureSource, recorder, listenMs)`; `progress: StateFlow<CaptureProgress>`, `addMarker(kind, note)`, `finish()`, `cancel()`, `await(): CaptureData` (outcome COMPLETE / PARTIAL / CANCELLED). A failed connect yields a PARTIAL capture. The port keeps the link open after it emits `Finished`, so the guided markers of step 4 tag live frames, until `review()` freezes the capture or `reset()` aborts it; hard cap 120 s.

**Read-only guarantee.** The ports have no method that sends application data. On the wire: BLE: connect, ATT MTU request, service discovery, plain reads of Device Information (0x180A) and Generic Access (0x1800: 0x2A00, 0x2A01) only, and the standard CCCD write that enables notify/indicate; USB: descriptor reads and passive IN reads, for CDC-ACM/FTDI/CH34x/CP210x the standard line setup (baud, 8N1) to the bridge chip, no DTR/RTS change, no data OUT; Classic BT: RFCOMM connect, read only; LAN: one TCP connect, one HTTP GET `/` (private addresses, 4 KiB cap). Tests assert this with recording fakes.

**Raw-frame tap.** `core/detector`: `RawFrameTap`, `TappingTransport(delegate, tap)`; `DetectorCaptureRecorder.tap` is a ready-made tap. No behaviour change for drivers.

**Limits.** Per stream 512 KiB, total 2 MiB, 20 000 frames, 4 KiB per frame, 120 s; hits are listed in `CaptureData.truncated`.

**Redaction + ZIP v2.** `CaptureExporter.prepare(data, include, hasher, options)` returns the exact files; `CaptureZipWriter`, `CaptureZipReader` (v1 guide reports stay readable). `CaptureRedactor` is hex-aware (serials as ASCII/UTF-16LE/32-bit numbers, addresses as bytes in either order or text, IPs, e-mail, coordinates, possessive owner names); masked payload bytes are zeroed and listed in `redacted`. `ShareGroup` maps 1:1 to the UI's `CaptureGroup`.

**Review preview.** `CapturePreviewBuilder.build(...) -> CapturePreview(groups, files with highlighted lines, totalBytes, removed, notIncluded)` from the same `PreparedCapture` as the ZIP.

**Save for later.** The UI wires `core:capture`'s tested `CaptureStash` (30 days, reminder five days before deletion; display facts are stored beside the ZIP). There is no second store.

**Dev tool.** `./gradlew :tools:capture-to-driver:generateDriver -Pcapture=<zip> -Pname=<Name> [-Poutput=<dir>]`; format in `docs/drivers/CAPTURE_FORMAT.md`.
