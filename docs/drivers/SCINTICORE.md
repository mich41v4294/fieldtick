# ScintiCore V1

FieldTick support for the **ScintiCore V1** open-source scintillation dosimeter and 4096-channel gamma
spectrometer by OK1GAL (<https://github.com/OK1GAL/ScintiCore_V1>), implemented from the upstream
specification and firmware — not from a placeholder protocol.

The driver (`core/detector-scinticore`) is **supported, hardware validation pending**. Its wire
formats were compared command by command with the firmware source (see [Firmware verification](#firmware-verification))
and with the published protocol documents — two independent sources — and covered by simulator and
fake-device tests; no physical ScintiCore unit has been tried yet. The ScintiCore *simulator* driver stays a
developer-mode tool.

## Two ways to connect

| Mode | Link | What it is |
|---|---|---|
| **WIM BLE** | Bluetooth LE, service `555a0001-0000-467a-9538-01f0652c74e8` | The Wireless Interface Module (ESP32-C6, NimBLE) — the normal pocket-unit configuration. Advertises the name `ScintiCore`. |
| **DPU serial** | USB serial (115200 8N1), binary `$CMD` protocol | The Digital Processing Unit (RP2040) **directly, without the WIM**, on its 3.3 V TTL UART0 (FPC2) — via any USB-serial adapter (CH340/CP210x/FTDI/PL2303) or the RS-485 interface board. |

Notes:

- The DPU's **USB-C port is a separate ASCII debug/calibration CLI**, not the binary protocol. The
  driver therefore does not list the RP2040 CDC id (`2E8A:000A`); serial adapters are all ambiguous
  shared chips, so the driver **never auto-claims USB devices** — the user picks it explicitly.
- `$SBR` (baud switch) and `$SED` (raw EEPROM write) are deliberately not exposed: a baud switch
  would desynchronise the open transport, and raw EEPROM writes are a provisioning tool (use the
  USB-C CLI for that). Calibration goes through the verified `$SEO`/`$SEM` path instead.

## WIM BLE protocol (real UUIDs)

Base `555aXXXX-0000-467a-9538-01f0652c74e8`; all values little-endian; writes are *with response*;
notifications are plain NOTIFY; no bonding; preferred MTU 512.

| Characteristic | UUID suffix | Properties | Use |
|---|---|---|---|
| Live telemetry | `0002` | NOTIFY | 1 Hz push: `cps u16`, `dose µSv/h f32`, `battery % u8` |
| Hardware stats | `0003` | READ | `temperature °C f32`, `bias V f32` (bias is **never reported**: nothing in the WIM firmware writes it, so it always reads 0.0 V and the driver shows "not reported") |
| Detector config | `0004` | READ/WRITE | DPU buzzer/vibrator flags, `en_mult f32`, `en_offset i32`, `indicator_divider u16`; changed calibration/divider values are forwarded by the WIM to `$SEM`/`$SEO`/`$SID` (persisted to EEPROM) |
| UI & audio config | `0005` | READ/WRITE | WIM beep, piezo clicks, OLED histogram log/sleep (NVS-persisted) and BLE click stream enable (**RAM only**: boots off, neither loaded nor saved. The driver does not switch it on: every UI-config write also rewrites the WIM's NVS flash and enabling it would load the link, so it stays the user's choice) |
| Detector command | `0006` | WRITE | `0x01` = clear spectrum (`$SCH`) |
| Spectrum request | `0007` | WRITE | `start u16, len u16` (e.g. `00 00 00 10` = all 4096) |
| Spectrum data | `0008` | NOTIFY | chunks of `start u16, N u16, counts u32[N]`; the firmware paces chunks `min(125, (MTU−7)/4)` channels apart by 15 ms |
| Power control | `0009` | WRITE | `0x69` = graceful ~3 s shutdown, then battery power is cut |
| Click stream | `000a` | NOTIFY | one 1-byte notification per detected pulse burst (only while `ble_clicks_enabled` is set; `PULSE_EVENTS` is claimed only when the stream is already on at handshake) |

The driver requests the full spectrum on demand and reassembles the chunks. The WIM answers a request from
its 1 Hz `ble_app_task` loop (so up to ~1 s of latency) and paces chunks 15 ms apart: ≈0.5 s at MTU 512
(125 channels per notification), roughly twice the packets at MTU 256, ≈15 s at the 23-byte MTU floor. The WIM
firmware does not set a preferred MTU itself, so the negotiated value is whatever NimBLE's default allows.

**The WIM serves spectra from its own cache, not from the DPU.** The firmware's
`detector_refresh_task` copies one 128-channel `$RHB` block per second into a 4096-channel cache,
so a full sweep takes ~32 s and a read can lag the DPU by up to that long. `ResetSpectrum`
(`0x01`) is fire-and-forget: the WIM acks the GATT write, then queues `$SCH` to the DPU (which
zeroes *its* histogram), but it does **not** zero its own cache — an immediate spectrum read can
still show pre-clear counts until the affected blocks are refreshed (≤ ~32 s). This is documented
firmware behaviour, not a race the driver papers over.

**Failure sentinels in characteristic `0004`.** The same refresh loop re-reads `$REM`, `$REO` and `$RID`
from the DPU about once a second and stores `en_mult = -1.0` and `en_offset = divider = 65535` when the DPU
does not answer. The driver treats these as "unknown", not as values: the BLE handshake still succeeds,
`ENERGY_CALIBRATION_WRITE` is withheld, the calibration and divider are not shown, spectra are returned
uncalibrated, and a calibration write is refused if the sentinels appear later (a write that differs from the
WIM's cache is forwarded to the DPU, so writing a sentinel back would corrupt the EEPROM). Likewise a
telemetry packet with an invalid dose float keeps its cps and battery and drops only the dose. Telemetry also
cannot tell "no counts" from "DPU not answering" (the WIM reports 0 for both).

**Telemetry sampling.** The WIM samples `$RCS` every second on its own 500 ms schedule and pushes telemetry from
a separate 1 s loop, so a one-second window can occasionally be pushed twice or skipped: `counts` of a single
reading is "the DPU's last window as last seen by the WIM", and the rate (not the exact total) is what to trust.
`counts_per_second` is a `uint16_t` on the DPU and wraps at 65 536 cps.

`PowerOff` writes `0x69`, treats the link drop that follows ~3 s later as success and completes the
stream normally. Click notifications are surfaced as `DetectorEvent.Pulses` (one offset per
notification, window = time since the previous click) behind `Capability.PULSE_EVENTS`; like
elsewhere in the app they are diagnostics/record-count information — tick audio is synthesized from
the count rate, not from the click stream.

**Temperature.** Hardware stats (`0003`) are READ-only (the WIM does not push them), so the driver
polls them on the battery cadence (~10 s) and reports the temperature through `Status` events; the
`Capability.TEMPERATURE` claim is only made when the handshake proved the characteristic readable.
Parsing accepts the TMP102's full range (−60…125 °C).

## DPU serial protocol

16-byte frames `'$' | "CMD" | payload[10] ('X'-padded) | additive checksum | '\n'`; the `$RHB`
bulk response is 518 bytes (`"$RHB" | 128 × u32 LE | checksum | '\n'`). Little-endian throughout.

**Checksum caveat (firmware, `serial_comm.c`):** `tx_checksum()` leaves its accumulator uninitialized
(every frame) and, for standard frames, is called with the full size 16 so it also sums the stale checksum
and terminator slots; the checksum bytes of *standard and bulk frames* are therefore not reliable and the
RX side never validates checksums (the WIM firmware's request checksums have the same flaw). The driver validates the `$CMD` header and `'\n'` terminator, accepts frames whose
checksum mismatches (counting them for diagnostics), and retains correctly framed `$RHB` payloads
instead of rejecting every block on real firmware. Requests are sent with a correct additive checksum.

Commands the driver actually sends: `$RUS` (ping), `$RCS` (counts in the last 1 s window), `$RDS`
(µSv/h), `$RDT` (temperature, offset-encoded around `0x7FFFFFFF`), `$RBV` (bias setpoint/measured),
`$RIL` (comparator threshold), `$RDE` (keV/s), `$RST` (detector head type), `$RHB` (spectrum
blocks), `$SCH` (clear), `$REO`/`$SEO`, `$REM`/`$SEM` (energy calibration), `$RID` (indicator
divider, read-only), `$RPS`/`$SPS` (buzzer/vibrator with apply masks), `$RCE` (hardware click
output, read-only). The write-side `$SID`/`$SCE` and the single-channel `$RHG` are deliberately
never sent — the divider and the click output are reported as read-only vendor settings, and the
spectrum is read as 32 × 128-channel `$RHB` blocks. `$SBR`/`$SED` are not implemented (see above).
The DPU answers every command with a matching header; unknown commands answer `$ERR`, which the
driver surfaces as a protocol error (polling continues). The firmware has **no** signal for "bad value": a
reply the driver refuses (a NaN/negative/absurd dose float — only possible with a blank or corrupt EEPROM dose
coefficient, since dose is `keV/s × coefficient`) is a typed `InvalidPayload` result, so the request fails
fast instead of timing out; the poll then just omits the dose, and a streak of 30 rejections raises one
diagnostic. (The upstream "NaN at 0 cps" erratum concerns an unused average, not `$RDS`.) The DPU's RX ISR
blocks until 15 bytes follow a `'$'`, so a partial frame from an earlier session can swallow the start of the
next request; the handshake ping therefore retries after a `$ERR` as well as after silence.

Firmware quirks known and tolerated: `$RDT` encodes `(int)(T × 1000)` (truncation toward zero); `$RBV` with
B4≠0 multiplies the ADC reading by 13 instead of 13.2093 (reads ≈1.6 % low, noted in diagnostics);
`$RHB` with a block number above 31 reads outside the histogram (the driver only requests 0..31);
`counts_per_second` is a `uint16_t`; the `$SRH` reply's B4 and the `$SBR` reply's checksum/terminator slots
carry stale bytes of the previous reply (`$SBR` is never sent).

**`$SEM`/`$REM` precision.** The DPU stores `sent / 1000.f` as a float and answers `(uint32_t)(mult × 1000.f)`,
which truncates: 184 of the first 20 000 values (0.251 → 0.250) read back one step low, and a few cannot be
reached at all. The driver sends the rounded value, pre-compensates where a +1 or +2 makes the read-back exact
(slopes from 4.002 keV/ch up), and otherwise accepts a read-back within 0.001 keV/channel as `WRITTEN` with a
note. Only the changed coefficient is sent (an offset-only restore never rewrites the slope).

**Handshake strictness.** `$RUS` (with retries), `$REO`, `$REM` and `$RPS` are strict: a firmware
that does not answer them fails the connection loudly, because calibration reporting and verified
peripheral writes depend on them. `$RST`, `$RCE` and `$RID` are informational — a firmware variant
that does not answer them degrades the session (the fields stay absent; the failures are listed in
diagnostics under `link.degraded_reads`) instead of blocking the connection.

Serial mode polls `$RCS` + `$RDS` at 1 Hz and `$RDT` every 5 s; spectra are read as 32 × 128
`$RHB` blocks. `sound.on` maps to the DPU buzzer, `vibration.on` to the coin vibrator (both
`$SPS` + `$RPS` read-back verified); the hardware click output (`$RCE`/`$SCE`) and the indicator
divider (`$RID`) are reported as read-only vendor settings (`reg.click_output`,
`reg.indicator_divider`) — there is no app command for a hardware click *output* enable.

## Capabilities and settings

| | WIM BLE | DPU serial |
|---|---|---|
| Count rate / dose rate / exact 1 s counts | ✓ (device-computed µSv/h) | ✓ (device-computed µSv/h) |
| Battery | ✓ (telemetry) | — (not reported on the UART) |
| Temperature | ✓ (hardware stats) | ✓ (`$RDT`) |
| Spectrum + reset | ✓ (4096 ch, chunked) | ✓ (4096 ch, 32 blocks) |
| Sound / vibration control | sound only (WIM piezo clicks; the WIM stack does not forward buzzer/vibrator) | both (`$SPS`) |
| Settings backup / restore, energy-calibration restore (confirmed, same unit) | ✓ | ✓ |
| Click stream | only if already enabled on the WIM (`PULSE_EVENTS`) | — |
| Power off | ✓ (`0x69`) | — (no power command on the UART) |
| Diagnostics / firmware info | ✓ | ✓ |

Neither link reports a firmware version, a serial number or an update path: identity uses the
transport address as the serial, firmware shows "unreported", and the firmware update path is
`Unknown` with an explanatory note — updates happen over USB with vendor tooling (RP2040
BOOTSEL/UF2 for the DPU, Espressif tools for the WIM), which FieldTick does not implement.

The device computes its own µSv/h from coefficients in the SiPM carrier EEPROM (not readable over
either link). `DetectorProfile.cpsPerMicroSvH` is therefore a documented placeholder (30) used only
for the app's derived-dose fallback and σ statistics; the device's own dose rate is always preferred.

**Calibration restore semantics.** The energy offset is an unsigned 16-bit keV value (`$SEO`, and
the `en_offset` i32 of characteristic `0004` can only be *read* as a signed value): a calibrated
offset outside `0..65535` keV (e.g. a negative intercept) cannot be stored and is reported
`SKIPPED` with a note — never silently clamped to a different calibration. On the BLE link the
WIM forwards `$SEO`/`$SEM` to the DPU asynchronously and re-reads both from the DPU into characteristic
`0004` about once a second, so the driver waits 3 s after the write and verifies from that refreshed cache,
i.e. against the DPU (a failed forward reads back as the old value; a DPU that stopped answering shows the
sentinels and is reported `FAILED`). The write is based on a fresh read of `0004`, never on the handshake
snapshot. The serial link verifies the DPU directly (`$REO`/`$REM` read-back after the `$SEO`/`$SEM` ack).

## Why values may differ from the detector's display

- **Smoothing.** The detector's OLED shows the raw value of each 1 s window (cps as an integer, dose rate with two decimals), so it
  jumps by Poisson noise every second. FieldTick's Live hero shows an adaptive average over up to 10 s by default, which is
  steadier and follows real changes within a few seconds. Detector settings > Value display > "As on the detector" switches the
  hero to the raw per-record value (both modes use the same dose rate the detector sends; nothing is recomputed from cps).
- **±.** ScintiCore reports no uncertainty, so FieldTick uses Poisson counting statistics, `100 / sqrt(counts)` of the 1 s window,
  for the raw value; for the smoothed value the error shrinks with the length of the averaged window (about 1/sqrt of its length).
- **Dose.** The detector's total dose counts since the detector started; the session dose in FieldTick starts with the survey and
  integrates the same dose-rate samples. Recordings and exports always keep the raw per-second values.
- cps and dose rate are independent quantities (pulse count versus deposited energy), so their ratio is not constant.

## Simulator

`ScintiCoreSimulatorDriver` (`scinticore-sim`, developer mode) runs `ScintiCoreWimSimulator` behind
a loopback GATT link at MTU 512: 1 Hz telemetry, readable/writable config, MTU-aware chunked
spectrum with the firmware's 15 ms pacing, click stream and the ~3 s graceful power-off. Its data
are flagged simulated and keyed `scinticore-sim:SC-000042`.

The simulator reproduces the firmware's quirks, not an idealised device: the spectrum is served
from a WIM cache warmed at attach and refreshed one 128-channel block per second (32 s full sweep),
and `$SCH` zeroes only the simulated DPU histogram — so a post-clear read still shows pre-clear
counts until the cache drains, exactly like the real WIM. Its push loop is tied to the link:
dropping or closing the transport detaches the simulator, and closing the simulator connection
closes the transport, so no tick loop outlives a session.

## Source material

All paths below are in the **upstream** `OK1GAL/ScintiCore_V1` repository, not in this one:

- `docs/protocols/dpu_serial_protocol.md`, `docs/protocols/wim_ble_gatt_protocol.md`
- `firmware/dpu/serial_comm.c`, `firmware/wim/main/ble_task.c`, `firmware/wim/main/detector.c`,
  `firmware/dpu/debug.c`; the known-issues list in `docs/known_issues.md` is reflected in the
  driver's caveats
- `software/android/.../ScintillatorBleManager.kt` (upstream client; write types and session flow)
## Firmware verification

Compared against OK1GAL/ScintiCore_V1 commit `f719b925966620d98531883516547f030948e0e0` (software MIT,
hardware CERN-OHL-S-2.0; read-only, no firmware code is used here):

| Area | Firmware | Result |
|---|---|---|
| GATT service/characteristic UUIDs, properties | `firmware/wim/main/ble_task.c:20-31, 218-273` | match |
| Telemetry / HW stats / det-config / UI-config / spectrum request & chunk layouts, little-endian | `ble_task.c:46-190, 313-322, 334-340` | match |
| Chunk size `min(125, (MTU−7)/4)`, 15 ms pacing, request served by the 1 Hz loop | `ble_task.c:289-329, 344` | match |
| Click stream default | `UI.c:16`, `nvs_config.c:35-83`, `ble_task.c:472-521` | **fixed**: boots off, not persisted → `PULSE_EVENTS` claimed only when already on |
| Config cache sentinels (−1.0 / 0xFFFF) | `wim/detector.c:546-614, 748-767, 905-907` | **fixed**: treated as unknown |
| Spectrum cache (1 of 32 blocks per second, not cleared by `$SCH`) | `wim/detector.c:884-941` | documented (existing) |
| Bias on BLE | `wim/detector.c:375-417` (copy-paste bug, never scheduled) | documented: "not reported" |
| DPU frame/commands/payloads, `$ERR` | `firmware/dpu/serial_comm.c:58-519` | match |
| Checksum accumulator + stale bytes | `serial_comm.c:48-56` | match (documented) |
| `$SEM`/`$REM` float truncation | `serial_comm.c:306-326`, `detector.c:197-214` | **fixed**: compensated / tolerated |
| `$SPS` apply flags in B9/B10 | `serial_comm.c:148-158` | match (and a restore bug that swapped sound/vibration was fixed) |
| Units: cps u16, µSv/h f32, nGy/s f32, keV/s u32, bias µV, temperature (int)(T·1000)+0x7FFFFFFF | `detector.c:1-188`, `serial_comm.c` | match |
