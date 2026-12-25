# ScintiCore V1

FieldTick support for the **ScintiCore V1** open-source scintillation dosimeter and 4096-channel gamma
spectrometer by OK1GAL (<https://github.com/OK1GAL/ScintiCore_V1>), implemented from the upstream
specification and firmware — not from a placeholder protocol.

The driver (`core/detector-scinticore`) is **experimental** (developer mode only) until it has been
validated on physical hardware.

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
| Hardware stats | `0003` | READ | `temperature °C f32`, `bias V f32` (bias reads 0.0 V — the WIM firmware never polls `$RBV`, a documented known issue) |
| Detector config | `0004` | READ/WRITE | DPU buzzer/vibrator flags, `en_mult f32`, `en_offset i32`, `indicator_divider u16`; changed calibration/divider values are forwarded by the WIM to `$SEM`/`$SEO`/`$SID` (persisted to EEPROM) |
| UI & audio config | `0005` | READ/WRITE | WIM beep, piezo clicks, OLED histogram log/sleep, BLE click stream enable (NVS-persisted) |
| Detector command | `0006` | WRITE | `0x01` = clear spectrum (`$SCH`) |
| Spectrum request | `0007` | WRITE | `start u16, len u16` (e.g. `00 00 00 10` = all 4096) |
| Spectrum data | `0008` | NOTIFY | chunks of `start u16, N u16, counts u32[N]`; the firmware paces chunks `min(125, (MTU−7)/4)` channels apart by 15 ms |
| Power control | `0009` | WRITE | `0x69` = graceful ~3 s shutdown, then battery power is cut |
| Click stream | `000a` | NOTIFY | one 1-byte notification per detected pulse burst (while `ble_clicks_enabled` and subscribed) |

The driver requests the full spectrum on demand and reassembles the chunks (≈0.5 s at MTU 512,
≈15 s at the 23-byte MTU floor); `ResetSpectrum` writes `0x01`; `PowerOff` writes `0x69`, treats the
link drop that follows ~3 s later as success and completes the stream normally. Click notifications
are surfaced as `DetectorEvent.Pulses` (one offset per notification, window = time since the
previous click) behind `Capability.PULSE_EVENTS`.

## DPU serial protocol

16-byte frames `'$' | "CMD" | payload[10] ('X'-padded) | additive checksum | '\n'`; the `$RHB`
bulk response is 518 bytes (`"$RHB" | 128 × u32 LE | checksum | '\n'`). Little-endian throughout.

**Checksum caveat (firmware v0.1):** `tx_checksum()` leaves its accumulator uninitialized and is
called with `size = 16`, so the checksum of *standard* frames is computed over two stale bytes and
the RX side never validates checksums. The driver validates the `$CMD` header and `'\n'` terminator,
accepts standard frames whose checksum mismatches (counting them for diagnostics) and **does**
reject `$RHB` blocks whose (correctly computed) checksum mismatches. Requests are sent with a
correct additive checksum.

Commands used: `$RUS` (ping), `$RCS` (counts in the last 1 s window), `$RDS` (µSv/h), `$RDT`
(temperature, offset-encoded around `0x7FFFFFFF`), `$RBV` (bias setpoint/measured), `$RIL`
(comparator threshold), `$RDE` (keV/s), `$RST` (detector head type), `$RHG`/`$RHB` (spectrum),
`$SCH` (clear), `$REO`/`$SEO`, `$REM`/`$SEM` (energy calibration), `$RID`/`$SID` (indicator
divider), `$RPS`/`$SPS` (buzzer/vibrator with apply masks), `$RCE`/`$SCE` (hardware click output).
The DPU answers every command with a matching header; unknown commands answer `$ERR`, which the
driver surfaces as a protocol error (polling continues).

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
| Click stream | ✓ (`PULSE_EVENTS`) | — |
| Power off | ✓ (`0x69`) | — (no power command on the UART) |
| Diagnostics / firmware info | ✓ | ✓ |

Neither link reports a firmware version, a serial number or an update path: identity uses the
transport address as the serial, firmware shows "unreported", and the firmware update path is
`Unknown` with an explanatory note — updates happen over USB with vendor tooling (RP2040
BOOTSEL/UF2 for the DPU, Espressif tools for the WIM), which FieldTick does not implement.

The device computes its own µSv/h from coefficients in the SiPM carrier EEPROM (not readable over
either link). `DetectorProfile.cpsPerMicroSvH` is therefore a documented placeholder (30) used only
for the app's derived-dose fallback and σ statistics; the device's own dose rate is always preferred.

## Simulator

`ScintiCoreSimulatorDriver` (`scinticore-sim`, developer mode) runs `ScintiCoreWimSimulator` behind
a loopback GATT link at MTU 512: 1 Hz telemetry, readable/writable config, MTU-aware chunked
spectrum with the firmware's 15 ms pacing, click stream and the ~3 s graceful power-off. Its data
are flagged simulated and keyed `scinticore-sim:SC-000042`.

## Source material

- `docs/protocols/dpu_serial_protocol.md`, `docs/protocols/wim_ble_gatt_protocol.md` (upstream)
- `firmware/dpu/serial_comm.c`, `firmware/wim/main/ble_task.c`, `firmware/wim/main/detector.c`,
  `firmware/dpu/debug.c` (upstream; the known-issues list in `docs/known_issues.md` is reflected in
  the driver's caveats)
- `software/android/.../ScintillatorBleManager.kt` (upstream client; write types and session flow)