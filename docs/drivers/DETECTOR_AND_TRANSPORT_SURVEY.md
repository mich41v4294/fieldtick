# FieldTick: other detectors and transports (survey, 2026-12-23)

Research snapshot from 2026-12-23. At the time, source-code text was read through the GitHub API and no binaries were downloaded. The work packages below are a historical plan, not a current status report: the app now implements the multi-transport driver layer and the drivers listed in the [README](../../README.md#supported-detectors). See the individual driver documents for current capabilities and verification status.
Licence values come from the GitHub API (`license.spdx_id`). "none" means GitHub detects no licence file.

## 0. Headline findings (these change the ranking)

1. **openradiation/openradiation-mobile is Apache-2.0, the same licence as FieldTick.** It is IRSN's citizen-science app, written in TypeScript/Capacitor. It contains working drivers for:
   - **AtomFast, AtomSwift and AtomTag** over BLE;
   - **Safecast bGeigie** (BLEbee and bGeigieCast/Zen) over BLE;
   - **Bertin RadConnect** over BLE;
   - **Rium / Rium-2** over BLE and USB;
   - **Radiation Watch Pocket Geiger** over USB serial.

   We can port the logic directly, with attribution and a NOTICE entry.
   https://github.com/openradiation/openradiation-mobile/tree/master/src/app/states/devices
2. **The AtomFast BLE layout is confirmed by three independent sources.** These are OpenRadiation (Apache-2.0), devbis/ble2mqtt (MIT, 207★) and VibeEngineering-LLC/atomfast-esp32 (MIT).
3. **The KC761 (MEASALL/DEEPACE) has a vendor programming manual.** The manual is "KC761x编程手册", V1.8, 20 pages, and is not public. GImDX/kc761-ha (MIT) transcribes it.
   - Over BLE it uses the **NUS RX/TX characteristic UUIDs under a non-NUS service** (`59462f12-9543-9999-12c8-58b459a2712d`).
   - It **does not answer when the MTU is below 185.**
   - It has a full spectrum. The KC761 is one of the most popular RadiaCode alternatives among EU collectors.
4. **CurieFinder (ATonda/CurieFinder_app, GPL-3.0) is a Czech prospecting app**, with CS/SK/PL/HU UI. It shows what CZ users actually connect:
   - RadiaCode;
   - Raysid;
   - KC761;
   - Rad Pro (FNIRSI GC-01) over USB CDC;
   - DIY ESP32 Classic-BT SPP boards sending `CPS=… RATE=… BG=…` lines.

   This is the best popularity evidence for CZ. Because it is GPL, cite it and do not copy code.
5. **FieldTick targets SDK 37** (`app/build.gradle.kts`). Any LAN/Wi-Fi transport therefore needs the **`ACCESS_LOCAL_NETWORK` runtime permission** (Android 17 local network protection). Without it, TCP connects time out and UDP returns EPERM.
   - The permission is in the NEARBY_DEVICES group, which already holds BLUETOOTH_CONNECT. It must still be declared and requested, but the system auto-grants it without a dialog if the group is already granted (verify on device).
   - The NsdManager picker (`DiscoveryRequest.FLAG_SHOW_PICKER`) avoids the permission entirely.
6. **On GrapheneOS, USB is "Charging-only when locked" by default.** Existing USB connections survive locking. A re-plug, cable wiggle or device brown-out **while locked cannot reconnect until the user unlocks**. The USB transport needs an explicit "Unlock phone to reconnect USB" state, not a silent backoff loop.
7. **RadiaCode itself has a USB path**, a bonus for the user's RC-110.
   - cdump/radiacode (MIT) `transports/usb.py` uses VID 0x0483 / PID 0xF123 and raw **bulk** endpoints, OUT 0x01 and IN 0x81. This is not CDC.
   - usb-serial-for-android does not cover it, but plain `UsbDeviceConnection.bulkTransfer` does.
   - The request/response framing is the one the BLE driver already speaks.
   - This gives wired RadiaCode with charging and no BLE drops.
8. **Wi-Fi, honestly assessed: almost nothing in the prospecting space is usable live over Wi-Fi in the field.**
   - GQ GMC-500+/600+ (and 320+V5) Wi-Fi only **pushes to gmcmap.com**. There is no local API. The device is an HTTP client; you can point it at another URL with SETWEBSITE/SETURL, but it reports only once per period of a minute or more.
   - uRADMonitor's local `http://<ip>/j` JSON comes from **fixed stations**.
   - KC761's "LAN" is **wired RJ45/PoE, TCP port 7601**.
   - Only DIY ESP32 boards and BLE-to-Wi-Fi gateways (ESPGeiger, MultiGeiger, atomfast-esp32) offer local HTTP or MQTT.

   Wi-Fi is the lowest-value transport. USB serial and Classic SPP are worth more.

## 1. Ranked recommendation

The score weighs value to this user (CZ/SK prospecting, Android plus watch) against effort and licence risk. "Class" uses the four required categories:
- **OFFICIAL**: vendor-documented;
- **OSS-PERMISSIVE**: an MIT, BSD or Apache implementation exists;
- **RE**: reverse-engineered with no official doc;
- **CLOSED**.

GPL-only code is flagged in Notes: implement from the protocol facts and do not port the code. Popularity marked "(impression)" is unverified. The hard evidence is CurieFinder's device list (a CZ app), GitHub stars, and the Tindie and physicsopenlab reviews.

| # | Device(s) | Link | Data | Class | Effort | Notes |
|---|---|---|---|---|---|---|
| 1 | **KC761A/B/C/CN** (MEASALL / DEEPACE) | BLE (NUS chars, custom service), also RJ45 TCP :7601 | CPS, dose rate, accumulated dose, **spectrum 1024/2048/4096 ch**, battery, temperature, pressure, device info and FW versions | OFFICIAL (vendor manual, not public) + OSS-PERMISSIVE (kc761-ha MIT transcription) | M | Popular CsI spectrometer in the EU. Needs MTU 185 or more, and a `serviceUuid` parameter on `NordicUart.profile()`. Several clients can be connected at once. Write commands are risky (kc761-ha keeps them off by default). |
| 2 | **AtomFast / AtomSwift / AtomTag** (KB Radar) | BLE custom service | dose rate (float), dose, counts per 2 s, battery %, temperature; FW from 0x180A/0x2A26 | OSS-PERMISSIVE (OpenRadiation Apache-2.0; ble2mqtt MIT; atomfast-esp32 MIT) | S | Popularity (impression): very common in CZ, PL, UA and RU communities. Fixed 13-byte frame every 2 s, no handshake. There is a settings characteristic for beep/vibration. |
| 3 | **RadiaCode over USB** (own device) | USB vendor bulk | same as BLE | OSS-PERMISSIVE (cdump MIT) | S–M | Reuses the existing protocol and needs only a bulk transport. |
| 4 | **Rad Pro firmware** (FNIRSI GC-01/GC-03, Bosean FS-600/1000/5000, FS2011, GQ GMC-800, UNI-T UT334A) | USB serial (CDC on STM32/CH32, or CH340) | tubeRate (cpm), lifetime pulse count, battery V, tube sensitivity, device ID and FW, datalog download | OFFICIAL (`docs/comm.md`, MIT repo) | S | Plain-text `GET x` / `OK v` protocol at 115200 8N1. Cheap and popular: 612★ on GitHub, and the devices cost roughly 30–60 € (impression). |
| 5 | **Generic text-line Geiger** (DIY ESP32/HC-05, CurieBT-style `CPS=…`, MightyOhm, bare CPM) | Classic BT SPP, USB serial, or BLE NUS/HM-10 | CPS/CPM, optional rate and battery | OFFICIAL per kit (MightyOhm usage page) / de-facto | S–M | One configurable driver: regex or key=value plus a tube factor. The CZ DIY scene uses it (CurieFinder). |
| 6 | **GQ GMC-300/320/500/600/800** (stock FW) | USB serial (CH340 1A86:7523) | CPM, CPS, battery V, version, serial, history flash dump, config, clock | OFFICIAL (GQ-RFC1201 v1.40 / GQ-RFC1801 v1.00, "Distribution of this memo is unlimited") + OSS-PERMISSIVE (pygmc MIT) | M | Popular entry-level counters (impression).  Probe order on a shared CH340 or STM32 port: first `GET deviceId\r\n` (Rad Pro, harmless to GQ), then `<GETVER>>` at 115200, then at 57600. A GMC-800 may run stock GQ firmware or Rad Pro on the same hardware. Quirks: baud rates differ by model and firmware (57600/115200), docs contain errors, GMC-800 docs are wrong (see pygmc footnote). |
| 7 | **Safecast bGeigie Nano / bGeigieCast / bGeigieZen** | BLE (BLEbee-compatible service) | `$BNRDD` line: CPM, 5-s counts, total, GPS, validity flags | OFFICIAL format (bGeigieNanoKit README table) + OSS-PERMISSIVE (OpenRadiation Apache-2.0; bGeigie-Drive MIT) | S | Fits the existing Safecast map layer and could later upload. Few units in CZ. Safecast firmware repos have no licence file, but only the facts are needed. |
| 8 | **Open Gamma Detector** (NuclearPhoenix, RP2040/Pico 2) | USB CDC | events (ADC bin per pulse) or spectrum lines, info, settings, recording | OFFICIAL (the maker documents the commands in a GPL-3.0 repo) | M | GPL-only code, so implement from the documented commands and do not port code. Open-hardware spectroscopy, better as a home or bench device than a field one. |
| 9 | **MultiGeiger** (ecocurious, ESP32) | BLE standard Heart Rate service 0x180D (CPM in the HR measurement), Wi-Fi | CPM, tube type | OFFICIAL (docs); firmware is GPL | S | Mostly German stationary units. Trivial with a standard GATT service. |
| 10 | **KB Radar Atom Spectra / Atom-Nano / GS-MAX** ("shproto") | USB serial | histogram, CPS, stat, text commands (`-sta`, `-sto`, `-rst`, `-inf`) | RE + OSS-PERMISSIVE (atomspectra-esp32 MIT); also GPL (Impulse GPL-3, BecqMoni GPL-2) and nanopro (no licence) | M–L | Bench spectrometers. Framing: 0xFE start, 0xFD escape, 0xA5 end, CRC16 (Modbus table). |
| 11 | **Radiation Watch Pocket Geiger** (Type 5) | USB serial 04D8:F46F, 38400 | hits plus noise flag | OSS-PERMISSIVE (OpenRadiation) | S | Japan-centric and rare in CZ. The sensor is a PIN photodiode (X100-7, vendor), not a tube: the line-geiger preset reports `semiconductor`. |
| 12 | **RADEX ONE / RD1212** (Quarta-Rad) | USB (CP210x) | stored readings, current values | RE (luigifab/python-radexreader GPL-2.0) | M | GPL-only code, so implement from facts and do not port code. Popularity (impression): moderate in RU and the EU. |
| 13 | **Gamma-Scout** (incl. "Online") | USB serial (FTDI) | log readout; the Online model also gives live pulses | RE (gammascoututil GPL-3, johannes-bauer.com RE notes) | M | GPL-only code, so implement from facts. Popularity (impression): popular in Germany. Live data only on the Online model. |
| 14 | **uRADMonitor** A3 / KIT1 / D | LAN HTTP `/j` JSON | cpm, temperature, pressure, humidity… | RE / de-facto (used by weewx-uradmon GPL, uRADMonitorX) | S | Fixed station. Only useful as a "home background" reference. |
| 15 | **ESP32 DIY Wi-Fi Geigers** (ESPGeiger GPL-3, MultiGeiger v2, OpenRad…) | LAN HTTP/MQTT | cpm, µSv/h | heterogeneous | M | No common API. A "poll JSON URL with a JSONPath" driver would be the only sane approach. |
| 16 | **Ecotest TERRA with Bluetooth** (MKS-05) | Bluetooth (type unverified, probably Classic) | real-time results; official "GS Ecotest" Android app | OFFICIAL-but-unavailable: Ecotest's page reportedly offers "a description of the communications protocol with the PC", but it could not be retrieved (404 or missing link) | M once the document is obtained | Popularity (impression): Ecotest/TERRA is common in CZ, but the BT variant is a niche professional model. Ask Ecotest for the PDF. |
| 17 | **Bertin RadConnect**, **Rium** | BLE/USB | counts, temperature, voltage, memory download | OSS-PERMISSIVE (OpenRadiation) | S | Professional French devices. Low CZ relevance. |
| — | **Soeks**, **Better Geiger S-1**, **Radiation Hunter**, **FTLab Smart Geiger** (audio jack and BT "Pro"), **Polimaster PM1703xx-BT** (Polismart), **Thermo RadEye**, **Mirion/Canberra**, **Kromek D3S**, **GQ Wi-Fi local** | various | — | CLOSED (nothing public found); Better Geiger S-1: no data link found; **RadEye, Mirion/Canberra and Radiation Hunter were not researched in depth and are assumed closed** | — | Don't pursue. RadAngel has only an unlicensed 2015 HID prototype (thinrope/kromek-prototype). Kromek D3S software is closed. |
| — | **Theremino / Gamma Spectacular GS-PRO** (sound-card MCA) | analogue audio into the phone | pulse-height spectrum from raw audio | Theremino/PRA freeware, Impulse GPL-3 | L | Needs a USB-C audio interface with line or mic input and our own pulse-shape DSP. Not worth it. |

**Suggested order:**
1. AtomFast family, KC761 and bGeigie (BLE only, no refactor needed).
2. Transport refactor.
3. USB: RadiaCode-USB, Rad Pro, GQ.
4. SPP plus the generic text-line driver.
5. Open Gamma Detector and shproto spectrum over USB.
6. LAN.

## 2. Per-device details

### 2.1 KC761x
- Manual: KC761x编程手册 V1.8, covering the KC761A, B, C and CN. The vendor's official PC software "KCSDI" also exists.
  - Transcription and evidence ledger: https://github.com/GImDX/kc761-ha/blob/main/docs/PROTOCOL_EVIDENCE.md (MIT).
- BLE:
  - BLE 5.0.
  - Service `59462f12-9543-9999-12c8-58b459a2712d`. This was confirmed on one device; make it configurable.
  - RX characteristic `6E400002-…` (write) and TX characteristic `6E400003-…` (notify).
  - Max MTU 517. The device picks a 182- or 504-byte packet size and **does not respond when the MTU is below 185**.
  - Subscribing to TX turns on auto-upload: first a spectrum frame (A1), then a STATUS_DATA frame (flag 0xA3, 81 bytes) every second.
  - Frame layout: byte[1] is the flag and bytes [2..3] are the length (LE).
  - Read commands are 0x52–0x55, for example `[00,54,01,00]` and `[00,53,02,00]`.
  - Writes are 0x62/0x63/0x66 (time and control) and are unverified. 0x64 writes calibration, so never send it.
  - BLE notifications may drop packets; the manual says to recover by re-reading.
- LAN: RJ45 with 802.3af/at PoE. The device is the TCP server; port 7601 is observed but not documented.
- There is also a cloud link (plaintext with a 32-byte check value). Not relevant.
- Spectrum chunks are A0/A1 fragments with no total-channel field, so infer the length (kc761-ha discusses this).
- Popularity evidence:
  - physicsopenlab review: "excellent energy resolution";
  - Tindie (deepace) and hamradio.co.uk listings;
  - CurieFinder (CZ) supports it.
- A Prometheus BLE exporter also exists: chuangzhu/prometheus-kc761x-ble-exporter (no licence).
- **Driver-layer impact:**
  - `NordicUart.profile(serviceUuid = …)`;
  - `preferredMtu = 517` with a hard failure ("device needs MTU ≥ 185") when negotiation falls short;
  - the matcher should combine the name with the custom service UUID.

### 2.2 AtomFast / AtomSwift / AtomTag (KB Radar)
- Service `63462A4A-C28C-4FFD-87A4-2D23A1C72581`.
- Data (notify) characteristic `70BC767E-7A1A-4304-81ED-14B9AF54F7BD`.
- Settings (write) characteristic `ea50cfcd-ac4a-4a48-bf0e-879e548ae157`.
- Firmware version: 0x180A / 0x2A26.
- Frame: 13 bytes, every 2 s, little-endian.
  - Byte 0: flags.
  - Bytes 1–4: float32 accumulated dose (mSv).
  - Bytes 5–8: float32 dose rate (µSv/h).
  - Bytes 9–10: uint16 pulses.
  - Byte 11: battery %.
  - Byte 12: int8 temperature in °C.
  - Python struct format `<BffHbb` (ble2mqtt).
- Settings commands, 3 bytes `[cmd, u16 param BE]` (OpenRadiation):
  - 0x10 then 0x06: sound and vibration;
  - 0x10 then 0x04: sound only;
  - 0x0A: silent;
  - 0x13 with 0x0011: vibration only (marked TODO, buggy).
- Calibration constants from OpenRadiation:
  - AtomSwift: 47 cps per µSv/h;
  - AtomFast: `(cps*0.128*3600-40)/1000`.
- **Hardware check needed.** OpenRadiation's AtomFast `hitsAccumulationPeriod = 60000` contradicts its own comment ("6 s window"). Use the **device's float dose rate** as the primary value, and treat the counts as indicative until verified on hardware.
- Sources:
  - https://github.com/openradiation/openradiation-mobile/blob/master/src/app/states/devices/ble/abstract-atom-device.service.ts (Apache-2.0)
  - https://github.com/devbis/ble2mqtt/blob/master/ble2mqtt/devices/atom_fast.py (MIT)
  - https://github.com/VibeEngineering-LLC/atomfast-esp32 (MIT; says it matches the vendor's AtomSwift `AtomDeviceNRF.java`)
- Garmin apps by newenclave (MIT) also exist. The two Python AtomFast-KBRadar-py repos are GPL-3.
- Licence and ToS: the vendor app is closed. The protocol facts come from permissive sources. The device is read-only unless you write settings.

### 2.3 RadiaCode over USB
- `pyusb`, VID 0x0483, PID 0xF123. It writes to EP 0x01, reads from EP 0x81 in 256-byte reads, and drains on open.
- Only the first 60 lines of `usb.py` were read. Response reassembly from 256-byte reads, presumably with a length prefix, is **unverified**.
- Hardware check: confirm that the RC-110 enumerates as 0483:F123. cdump targets the RC-10x.
- **VID collision:** 0x0483 (STMicro) is also used by Rad Pro STM32 CDC and by the STM32 DFU bootloader (0483:DF11). Match on VID+PID plus the interface class (vendor 0xFF bulk vs CDC 0x02/0x0A). Never match on VID alone, which is what CurieFinder's `device_filter.xml` does.
- Source: https://github.com/cdump/radiacode/blob/master/src/radiacode/transports/usb.py (MIT).
- On Android: `UsbManager.requestPermission`, then `claimInterface` and `bulkTransfer`. No usb-serial library is needed.

### 2.4 Rad Pro (Gissio/radpro, MIT, 612★)
- Protocol: https://github.com/Gissio/radpro/blob/main/docs/comm.md
- Link: 115200 8N1, ASCII, CRLF.
- Requests are `GET <var>` / `SET <var> <v>` / `RESET datalog` / `START bootloader`.
  - Responses are `OK [v]` or `ERROR`.
  - After opening the port, wait about 100 ms and flush.
- Variables:
  - deviceId (`OK FS2011 (STM32F051C8);Rad Pro 2.0;9748af1b`): hardware, firmware and ID;
  - devicePower;
  - deviceBatteryVoltage;
  - deviceTime / deviceTimeZone;
  - tubeType, tubeTime, tubePulseCount (u32, wraps);
  - tubeRate (cpm, 3 decimals, updated each second);
  - tubeSensitivity (cpm per µSv/h);
  - tubeDeadTime(+Compensation);
  - tubeHVFrequency / tubeHVDutyCycle;
  - electric/magneticField;
  - `datalog [start] [end] [max]` (semicolon-separated records, first record is the field names, `;;` marks a new session, ends with `;ERROR` on interruption);
  - randomData.
- No dose-rate command: dose rate = tubeRate ÷ tubeSensitivity. Most accurate rate: the difference in tubePulseCount over time.
- Devices: FS2011/YT-203B, Bosean FS-600/1000/5000, FNIRSI GC-01/JT-RAD01, GC-03, GQ GMC-800, UNI-T UT334A.
- USB IDs seen in CurieFinder: STM32 CDC 0x0483, WCH CH32 CDC 0x4348, CH340 0x1A86, CP210x 0x10C4.
- Rad Pro itself has **no BLE**. CurieFinder's "RadPro BLE" is an HM-10 (FFE0/FFE1) or NUS bridge sending `CPS=… VBAT=… RATE=… DEVICE=…`.
- Also: the Bosean FS-5000 *stock* firmware is a binary `AA … 55` protocol on CH340, partly reverse-engineered (radpro issue #11 and the brookst gist). Skip it: Rad Pro replaces it.
- `START bootloader` exists, but FieldTick should **not** do firmware updates for third-party devices.

### 2.5 GQ GMC (stock firmware)
- GQ-RFC1201 v1.40 (2015): GMC-280/300/320, 57600 or 115200 depending on firmware.
  - https://www.gqelectronicsllc.com/download/GQ-RFC1201.txt
- GQ-RFC1801 v1.00 (2018): GMC-500/500+/600/600+, 115200 by default.
  - https://www.gqelectronicsllc.com/download/GQ-RFC1801.txt
- Commands use the form `<CMD>>`:
  - GETVER, GETCPM (u32), GETCPS, GETMAXCPS, GETCPMH/GETCPML (500+ dual tube);
  - HEARTBEAT1/0 (pushes a 1-s count every second, good for live streaming);
  - GETVOLT, GETSERIAL, GETGYRO;
  - SPIR (history flash dump);
  - GETCFG/ECFG/WCFG/CFGUPDATE;
  - GETDATETIME/SETDATETIME*;
  - POWERON/OFF, REBOOT, FACTORYRESET, KEY0–3, ALARM/SPEAKER;
  - Wi-Fi config (SETSSID/SETWIFIPW/SETWEBSITE/SETURL/SETUSERID/SETCOUNTERID/SETPERIOD, WiFiON/OFF, AT passthrough to the ESP8266).
- Licence: "Copyright (C) GQ Electronics LLC (2018). All Rights Reserved. **Distribution of this memo is unlimited.**" Implementing the protocol is fine.
- Open source: Wikilicious/pygmc (MIT, active 2026-12, GMC-800 confirmed). Footnote: "Incorrect documentation caused incorrect implementation with pygmc<=0.10.0". Also chaim-zax/gq-gmc-control (GPL-3) and GeigerLog (GPL-3).
- USB chip: CH340 1A86:7523. pygmc's known-issues page covers the Ubuntu brltty conflict.
- Wi-Fi: cloud push only (gmcmap.com). There is no local server.

### 2.6 Safecast bGeigie family
- Service `EF080D8C-C3BE-41FF-BD3F-05A5F4795D7F`.
  - The firmware names the characteristics from the BLEbee's own (serial-RX) side, so the names are inverted from the phone's view. Verified in `bgeigiecast/bluetooth_reporter.cpp`:
    - `CHARACTERISTIC_DATA_RX_UUID` `A1E8F5B1-696B-4E4C-87C6-69DFE0B0093B` is READ|NOTIFY. The firmware calls `notify()` on it, so **we subscribe here**. OpenRadiation does the same.
    - `CHARACTERISTIC_DATA_TX_UUID` `1494440E-9A58-4CC0-81E4-DDEA7F74F623` is READ|WRITE|WRITE_NR, so we would write here (not needed).
  - Baud (R/W): `2FBC0F31-…`. BDADDR: `38117F3C-…`.
  - The UUIDs come from Safecast/bGeigieCast `bgeigiecast/bluetooth_settings.h`; bGeigieZen uses the same file.
  - Names: "BLEbee…" or containing "bGeigie".
- Format: https://github.com/Safecast/bGeigieNanoKit#readme (KEY table)
  - Fields: `$BNRDD,devId,ISO8601,cpm,cp5s,total,A|V,lat ddmm.mmmm,N|S,lon dddmm.mmmm,E|W,alt,A|V,nsat,hdop*CK`.
  - Header BNRDD (Nano), BMRDD (Mini) or BNXRDD (NX).
  - Checksum is NMEA-style XOR.
- OpenRadiation's parser uses `bufferCount(18)` on 20-byte notifications, which is fragile. Use the existing `DelimiterFramer('\n')` and validate the checksum.
- Licences: the Safecast firmware repos have **no licence file** (GitHub null). bGeigie-Drive (Android) is MIT. OpenRadiation is Apache-2.0. Only format facts are needed.
- Calibration: 334 cpm per µSv/h for the LND7317 (Nano default; OpenRadiation uses cps/5.56667, i.e. cpm/334).

### 2.7 Open Gamma Detector (OpenGammaProject, GPL-3.0, 397★)
- USB CDC (TinyUSB on RP2040/RP2350, revision 4.2 uses the Pico 2). Also a hardware UART.
- Commands (case-sensitive; `help` lists them):
  - `read spectrum|settings|info|fs|dir|file <f>`;
  - `set mode geiger|energy`;
  - `set out events|spectrum|off`;
  - `set baseline|trng|display|ticker <toggle>`;
  - `set averaging|tickrate <n>`;
  - `record start <min> <file>|stop|status`;
  - `reset spectrum|settings`;
  - `reboot`.
- Output: events are semicolon-separated ADC bins per pulse; spectrum is one semicolon-separated line per histogram.
- https://github.com/OpenGammaProject/Open-Gamma-Detector/blob/main/software/README.md
- The repo and Gamma MCA web app are GPL-3. Write our own parser from the command table.

### 2.8 Generic text-line Geiger driver (recommended)
Formats seen in the wild:
- **MightyOhm**: `CPS, 2, CPM, 15, uSv/hr, 0.08, SLOW|FAST|INST` at 9600 8N1. https://mightyohm.com/blog/products/geiger-counter/usage-instructions
- **CurieFinder / CurieBT** (ESP32 SPP): `CPS=X.X RATE=X.XXX BG=…`. Rad Pro bridges send `CPS=X.X VBAT=XmV RATE=X.XXX DEVICE=…`.
- **RH Electronics DIY Geiger (GK-B5)**: "linvor" HC-0x module at 9600, PIN 1234, CPM lines (Amarino-tweaked). https://sites.google.com/site/diygeigercounter/projects/android-pc-bt-graphing
- **Pocket Geiger**: `>hits,noise`.
- **bGeigie**: `$BNRDD…`.

Driver design:
- configurable presets plus a custom regex with named groups `cps|cpm|usvh|vbat`;
- a tube conversion factor (SBM-20, SBM-19, SI-3BG, SI-22G, LND-712, J305, custom);
- optional init/poll command strings;
- works over SPP, USB serial or BLE (NUS or HM-10 FFE0/FFE1).

Unknown devices must never auto-match. The user picks the preset.

### 2.9 Others (brief)
- **MultiGeiger** (ecocurious2/MultiGeiger, GPL-3): BLE Heart Rate Service 0x180D. HR measurement carries CPM, Body Sensor Location (0x2A38) carries the tube type, and the control point resets the counter. https://multigeiger.readthedocs.io/en/latest/usage.html
- **shproto** (Atom Spectra / Atom-Nano / GS-MAX):
  - Framing: START 0xFE, ESC 0xFD, END 0xA5, CRC16 (0xA001 reflected table, init 0xFFFF).
  - Modes: 0x01 histogram, 0x02 pulse, 0x03 text, 0x04 stat, 0xF3 bootloader.
  - Text commands: `-sta`, `-sto`, `-rst`, `-inf`, `-nos n`.
  - The stat payload has total_time, cpu_load, cps, lost_impulses…
  - MIT reference: VibeEngineering-LLC/atomspectra-esp32. GPL: ssesselmann/impulse (GPL-3), Am6er/BecqMoni (GPL-2).
- **Pocket Geiger Type 5**: 04D8:F46F at 38400; send `S\n`, receive `>hits,noise` (OpenRadiation).
- **RADEX ONE**: CP210x. luigifab/python-radexreader is GPL-2 and reverse-engineered.
- **Gamma-Scout**: johndoe31415/gammascoututil (GPL-3). RE notes at johannes-bauer.com/linux/gammascout/.
- **uRADMonitor**: `GET http://<ip>/j` returns JSON `{"data":{"id","type","cpm","temperature","pressure","humidity","uptime"…}}`. The unit is sensitive to frequent polling; use 20 s or more. (glennmckechnie/weewx-uradmon, GPL-3)
- **Ecotest TERRA BT**: official app "GS Ecotest" and "RadReader" (PDF manual on ecotestgroup.com). The protocol PDF was not retrievable. Email Ecotest.
- **Closed or no link**: Soeks (nothing found), Better Geiger S-1 (no BT data link found), FTLab FSG-001 (audio-jack signalling, undocumented; the "Pro" BT model is undocumented), Polimaster PM1703-BT (Polismart, nothing public), Thermo RadEye, Mirion, Kromek D3S (K-Spect closed; RadAngel only has an unlicensed 2015 HID prototype, VID 04D8 PID 0100).

## 3. Transports on Android

### 3.1 USB OTG serial
- **mik3y/usb-serial-for-android**: MIT, 5.7k★, v3.12.0, active in 2026-11.
  - Supported chips: FTDI FT232R/H, FT2232H, FT4232H, FT230X, FT231X, FT234XD; Prolific PL2303; SiLabs CP210x; QinHeng CH340/CH341A; CDC-ACM (CH343, CH9102, MCP2221, ATmega32U4, RP2040 TinyUSB, STM32 CDC, CH32 CDC); GsmModem; Chrome CCD.
  - CDC devices are detected by interface class since v3.5.0. Use a custom `ProbeTable` for odd VID/PIDs.
  - I/O options: `SerialInputOutputManager` (callback thread) or blocking `read/write` with timeouts.
  - https://github.com/mik3y/usb-serial-for-android
- **Permissions and discovery:**
  - An `USB_DEVICE_ATTACHED` intent filter on an activity, with `res/xml/device_filter.xml` listing VIDs/PIDs. A user tick on "always open with FieldTick" means no further prompt.
  - Otherwise `UsbManager.requestPermission(device, PendingIntent)`. The PendingIntent must be FLAG_MUTABLE with an explicit package on API 31+.
  - Also `UsbManager.deviceList` and `ACTION_USB_DEVICE_DETACHED`.
  - No runtime permission is needed beyond the per-device dialog.
- **Foreground service type:** `connectedDevice` explicitly covers USB. One runtime prerequisite is "Call `UsbManager.requestPermission()`"; holding BLUETOOTH_CONNECT also satisfies it. FieldTick already declares `connectedDevice|location`, so nothing new is needed. https://developer.android.com/develop/background-work/services/fgs/service-types
- **Power:** the phone supplies VBUS. Geiger counters draw tens of mA (CH340 about 10 mA plus the device's charging current). Devices with batteries (GMC, FNIRSI, RadiaCode) will **charge from the phone**, so expect noticeable battery drain on the phone. Note this in the UI. A Y-cable or power bank OTG hub is an option.
- **GrapheneOS:** default "Charging-only when locked". Existing connections persist, but new ones (including a re-enumeration after a device reboot or brown-out) are blocked until unlock. Detect this case: when the device detaches while `KeyguardManager.isDeviceLocked`, show "Unlock to reconnect USB" and do not count it as a failure for backoff. https://grapheneos.org/features (USB-C port control)
- **Which detectors use which chip:**

  | Device | USB interface |
  |---|---|
  | GQ GMC | CH340 1A86:7523 |
  | Rad Pro devices | STM32 CDC 0483, CH32 CDC 4348, CH340 or CP210x |
  | Open Gamma Detector | RP2040/RP2350 CDC |
  | RADEX ONE | CP210x |
  | Gamma-Scout | FTDI |
  | Pocket Geiger | Microchip CDC 04D8:F46F |
  | Rium | Atmel 03EB:2404 |
  | RadiaCode | vendor bulk 0483:F123 (not serial) |
  | Kromek RadAngel | HID 04D8:0100 |

- **USB HID:** only RadAngel (and possibly the SE International Inspector, unverified). Android reads HID via `UsbDeviceConnection` interrupt endpoints, or via `bulkTransfer` and `UsbRequest`. Not worth doing now.
- **Watch:** the Galaxy Watch has no OTG, so USB is phone-only.

### 3.2 Classic Bluetooth SPP (RFCOMM)
- API: `BluetoothDevice.createRfcommSocketToServiceRecord(UUID 00001101-0000-1000-8000-00805F9B34FB)`, then `connect()` (blocking; call `cancelDiscovery()` first).
  - The insecure variant is a fallback (CurieFinder does this).
  - Permission is BLUETOOTH_CONNECT, plus BLUETOOTH_SCAN for discovery. The FGS type is `connectedDevice`.
- Pairing: most HC-05/06 modules need a PIN (1234 or 0000). Use the system pairing dialog via `createBond()`, or let the user pair in Settings and list `bondedDevices`.
  - CompanionDeviceManager supports Classic BT (`BluetoothDeviceFilter`) and gives presence and keep-alive. This is the preferred discovery UI.
- Who uses it:
  - DIY HC-05/06 boards (RH Electronics GK-B5 "linvor");
  - ESP32-WROOM `BluetoothSerial` boards (CurieBT/CurieFinder HW). ESP32-S3, C3 and S2 have no Classic BT;
  - possibly Ecotest TERRA BT (unverified).
- Reliability: no MTU. It is a byte stream, so the existing `DelimiterFramer` fits. Detect disconnects through `IOException` on read. Reconnect with a socket reopen and backoff; there is no GATT-style 133 error.

### 3.3 Wi-Fi / LAN
Patterns:
- **Device acts as a LAN server.** Examples:
  - uRADMonitor (`/j` HTTP JSON, stationary);
  - KC761 TCP :7601 (wired);
  - ESP32 DIY boards (HTTP JSON, WebSocket, Telnet, MQTT client), such as ESPGeiger (GPL-3), WhyzaGC (MightyOhm serial over HTTP and Telnet), MultiGeiger;
  - atomfast-esp32 (HTTP JSON gateway).
- **Device pushes to the cloud only.** GQ GMC-320+V5/500+/600+ push to gmcmap.com and have no local API. You could repoint SETWEBSITE/SETURL at the phone (the device makes an HTTP GET with ID and CPM parameters, the exact format undocumented) and run a tiny HTTP server in FieldTick. Updates come once per minute or slower, and Android 17 needs ACCESS_LOCAL_NETWORK for inbound connections. Not recommended.
- **Device creates its own AP for field use** (ESP32 boards, MultiGeiger v2 at first boot).
  - Use `WifiNetworkSpecifier` with `ConnectivityManager.requestNetwork` (Android 10+). It shows a system dialog. Approval is remembered per app and per exact SSID or BSSID, but pattern requests always prompt.
  - The network has no internet access and is not the default, so bind sockets with `network.socketFactory` or OkHttp `.socketFactory(network.socketFactory)`, or with `bindProcessToNetwork` (avoid this: it breaks map tiles and uploads).
  - Mobile data stays the default network, so the map keeps working.
  - Release the request (`unregisterNetworkCallback`) when the session ends. https://developer.android.com/develop/connectivity/wifi/wifi-bootstrap
- **Phone hotspot**, with the detector as a client of the phone. This is the only practical field topology for push or LAN devices. The device IP is found through mDNS, or entered by the user.
- **Android 17 local network protection** (targetSdk 37 means it is enforced): https://developer.android.com/privacy-and-security/local-network-permission
  - Every outgoing or incoming TCP and UDP connection to LAN addresses, plus mDNS and `.local` resolution, needs `ACCESS_LOCAL_NETWORK`. It is in the NEARBY_DEVICES group. The app must still declare and request it, but the system grants it without a dialog when the group is already granted (the BT permissions).
  - NsdManager `DiscoveryRequest.FLAG_SHOW_PICKER` plus `resolveService` gives the IP **without** the permission. This is API 37 only, so gate it on `SDK_INT`. On API 36 and below the protection does not apply, and INTERNET is sufficient.
  - Missing permission shows up as TCP timeouts or UDP EPERM. Surface it as a specific error, not as "device unreachable".
- **Cleartext:** devices speak plain `http://`. A network security config `domain-config` cannot whitelist IP ranges, so either set `base-config cleartextTrafficPermitted=true` (broad) or use raw sockets/OkHttp to IP literals with a narrow config. Recommended: keep base-config cleartext off, and allow cleartext only for `*.local`, and through a dedicated OkHttp client for user-entered IPs. Note: `cleartextTrafficPermitted` is enforced by OkHttp and HttpURLConnection, not by raw sockets.
- **Background:** run under the existing `connectedDevice` FGS. Its prerequisites are satisfied by CHANGE_NETWORK_STATE or CHANGE_WIFI_STATE (normal permissions). Wi-Fi power save adds 100–300 ms of latency; consider `WifiManager.WifiLock` (LOW_LATENCY) while streaming.
- **Verdict:** field-usable over Wi-Fi means only ESP32 DIY boards and gateways (AP mode or phone hotspot). Everything else is stationary or cloud-only. Lowest priority.

### 3.4 Audio jack (FTLab Smart Geiger, Theremino, GS-PRO sound-card MCA)
- Phones without a jack need a USB-C audio adapter **with mic input** (a TRRS/CTIA dongle with a DAC, for example the Apple or Google USB-C dongle). Some cheap passive dongles have no mic.
- FTLab is powered or biased from the mic line, so behaviour with dongles is unknown, and the FTLab signalling is undocumented.
- Pulse counting from `AudioRecord` (`MediaRecorder.AudioSource.UNPROCESSED`, 48 kHz) is feasible. Use a threshold and refractory period, avoid AGC, and require `RECORD_AUDIO` plus the FGS type `microphone`, with while-in-use restrictions on starting it from the background.
- Spectrometry (Theremino, GS-PRO) needs 96–192 kHz, a known pulse shape and calibration. That is L effort for a niche benefit, and the existing tools are Windows-centric.
- Verdict: skip, or at most offer a "generic audio click counter" (S–M) later.
- **Current implementation:** counting (wired and acoustic) and sound-card pulse-height analysis are implemented in `:core:audiopulse` / `:core:audiopulse-android` / `:feature:audiopulse` and registered with the app through `LinkProfile.AudioInput`. See [`AUDIO_INPUT.md`](AUDIO_INPUT.md) for the current wiring and remaining hardware checks. The wait for WP-0 described above was historical.

## 4. Recommended transport architecture

The “current state” below describes the code at the survey date, not current main. The implemented API is documented in [`ADDING_A_DETECTOR.md`](ADDING_A_DETECTOR.md). At the survey date, a read-only look at `core/detector/src/main/kotlin/app/fieldtick/detector/` showed:
- `DetectorTransport` is GATT-shaped: `profile: GattProfile`, `mtu`, `write(data, characteristic: UUID)`, `read(characteristic)`, `InboundPacket(characteristic, bytes)`.
- `DetectorDriver` exposes `gattProfile` plus a BLE `AdvertisementMatcher`.
- `DriverRegistry.match(Advertisement)` handles the BLE scan.
- `LoopbackGattTransport` and `SimulatedPeripheral` are the test kit.
- The Android `GattTransport` lives in `app/src/main/kotlin/app/fieldtick/ble/GattTransport.kt`.
- Framers (`DelimiterFramer`, `LengthFieldFramer`, checksums) are already link-agnostic, which is good.

Proposal:

```kotlin
sealed interface LinkProfile {
    val name: String
    data class BleGatt(val gatt: GattProfile) : LinkProfile
    data class UsbSerial(val ids: List<UsbId>, val baud: Int, val dataBits: Int = 8,
                         val parity: Parity = NONE, val stopBits: Int = 1,
                         val dtr: Boolean? = null, val rts: Boolean? = null,
                         val openDelayMs: Long = 100, val flushOnOpen: Boolean = true) : LinkProfile
    data class UsbBulk(val ids: List<UsbId>, val iface: Int, val epOut: Int, val epIn: Int,
                       val maxPacket: Int = 256) : LinkProfile          // RadiaCode USB, future HID
    data class BtSpp(val namePattern: Regex?, val pin: String? = null,
                     val uuid: UUID = SPP_UUID, val insecureFallback: Boolean = true) : LinkProfile
    data class Tcp(val defaultPort: Int?, val nsdServiceType: String? = null) : LinkProfile   // KC761 :7601
    data class HttpPoll(val path: String, val periodMs: Long, val nsdServiceType: String? = "_http._tcp") : LinkProfile
    data class Mqtt(val topic: String) : LinkProfile                     // optional, needs broker
}

/** Logical channel: GATT characteristic, or the single stream of a serial/TCP link. */
sealed interface Channel { data class Gatt(val uuid: UUID) : Channel; data object Stream : Channel }
class InboundPacket(val channel: Channel, val bytes: ByteArray)

interface DetectorTransport {
    val link: LinkProfile
    val maxWrite: Int                 // MTU-3 for GATT, Int.MAX for streams
    fun setInboundHandler(h: (InboundPacket) -> Unit)
    fun setLinkListener(l: (TransportEvent) -> Unit)
    suspend fun write(data: ByteArray, channel: Channel = Channel.Stream /* or profile write char */)
    suspend fun read(channel: Channel): ByteArray = throw UnsupportedOperationException()
    suspend fun readRssi(): Int? = null
}
```

- **Drivers:**
  - `val links: List<LinkProfile>` replaces `gattProfile`. Keep a deprecated `gattProfile` getter for one release.
  - Matchers per link: `AdvertisementMatcher` for BLE; `UsbMatcher(vid, pid, manufacturer/product string regex)`; `SppMatcher(name regex)`; `NsdMatcher(serviceType, txt)`.
  - `DriverRegistry.match(DiscoveredEndpoint)`, where `DiscoveredEndpoint` is a sealed `Ble | Usb | Spp | Lan`.
  - USB matchers use VID+PID plus the interface class, never VID alone. 0x0483 covers RadiaCode bulk F123, Rad Pro STM32 CDC and the STM32 DFU bootloader DF11.
  - Ambiguous USB IDs (CH340 1A86:7523 is shared by GQ, Bosean stock and many others) must **never auto-claim**. Probe with a safe read-only command (`<GETVER>>` or `GET deviceId`) behind an explicit user choice, or ask the user.
- **TransportEvent** adds `PermissionLost` (USB revoked, LAN permission denied), `Detached` (USB) and `BlockedWhileLocked` (GrapheneOS).
- **Session or connection manager:** the watchdog rules stay the same: no data in N × the expected period leads to reconnect. Backoff differs by link:
  - BLE: existing behaviour (CDM presence).
  - USB: no backoff loop. Wait for `USB_DEVICE_ATTACHED`; if the phone is locked, show the unlock hint.
  - SPP: backoff 2→30 s.
  - LAN: backoff, and pause while the Wi-Fi network is lost (NetworkCallback).
- **Permissions:**

  | Link | Permissions |
  |---|---|
  | BLE | SCAN/CONNECT |
  | SPP | CONNECT (+SCAN for discovery) |
  | USB | per-device dialog only |
  | LAN | ACCESS_LOCAL_NETWORK (targetSdk 37), or the NSD picker |
  | Audio | RECORD_AUDIO |

- **FGS:** the existing `connectedDevice|location` covers BLE, SPP, USB and LAN. Audio would need `microphone`.
- **Testing:**
  - `LoopbackStreamTransport` (byte-stream twin of `LoopbackGattTransport`) with fault injection: drop, inject garbage, split every byte, coalesce writes, stall, permission revoked.
  - `FakeUsbHost` and `FakeLan` built on it.
  - Every new driver runs `DetectorConformanceSuite` over its loopback.
  - Golden-frame fixtures from public sources: `$BNRDD` samples from the bGeigieNanoKit README, Rad Pro `comm.md` examples, RFC1801 examples, Atom 13-byte frames, KC761 STATUS 0xA3 81 B.
  - Android instrumentation: a USB serial loopback with a CH340 dongle (TX→RX jumper), plus a manual test matrix on the Pixel/GrapheneOS phone.

## 5. Work packages (historical plan)

Dependencies: **WP-A can start now, in parallel with WP-0.** WP-B, C, D and F depend on WP-0. WP-E depends on WP-0 and can run alongside B, C and D using fakes.

### WP-A: BLE drivers that need no refactor (start now)
- **Scope:**
  - `:core:detector-atom`: AtomFast, AtomSwift, AtomTag.
  - `:core:detector-kc761`: status, device info and versions, spectrum.
  - `:core:detector-bgeigie`.
  - Optional `:core:detector-multigeiger`: HR 0x180D.
  - Add a `serviceUuid` parameter to `NordicUart.profile()`, and a "minimum MTU" failure path.
- **Acceptance:**
  - Each driver passes `DetectorConformanceSuite` against a simulator.
  - Atom reports dose rate from the float field, battery and temperature, and the FW version from 0x2A26.
  - KC761 refuses to stream below MTU 185 with a clear message, parses 0xA3 status (CPS, dose rate, battery, temperature) and assembles A0/A1 spectrum fragments. Write commands are disabled.
  - bGeigie subscribes to A1E8F5B1 (the firmware's "RX" characteristic, which is the NOTIFY one), validates the NMEA checksum, drops `V` (void) records from the dose rate, and reassembles lines across 20-byte notifications.
  - NOTICE attribution for OpenRadiation (Apache-2.0), with no GPL code copied.
- **Tests:**
  - golden frames;
  - split and coalesced notifications;
  - corrupt checksum;
  - KC761 dropped fragment, so no spectrum is published;
  - Atom with battery above 100 is ignored.

### WP-0: Link-agnostic transport refactor (blocks B, C, D, F)
- **Scope:**
  - `LinkProfile` sealed hierarchy, `Channel`, `DiscoveredEndpoint`, per-link matchers.
  - `DetectorDriver.links`.
  - Migrate the RadiaCode, ScintiCore and simulator drivers and `GattTransport`.
  - `LoopbackStreamTransport` and the fault injectors in `:core:detector-testkit`.
- **Acceptance:**
  - No behaviour change for RadiaCode and ScintiCore; all existing tests are green.
  - The conformance suite is parameterised over link type.
  - The registry never auto-claims a generic USB ID.
- **Tests:**
  - the existing suite;
  - new stream-loopback tests (byte-at-a-time delivery, 64 KiB bursts, drop mid-frame).

### WP-B: USB transports and drivers
- **Scope:**
  - `UsbSerialTransport` on usb-serial-for-android (MIT), with attach/detach receivers, a permission flow and a `device_filter.xml`.
  - `UsbBulkTransport` (RadiaCode 0483:F123).
  - Drivers: Rad Pro (text `GET`), GQ GMC (RFC1201/1801 with `HEARTBEAT1` streaming, version-dependent baud probing 115200→57600), RadiaCode over USB.
  - A GrapheneOS "unlock to reconnect" state.
- **Acceptance:**
  - Plug-in launches or offers FieldTick.
  - A live CPM or CPS reading arrives within 3 s for Rad Pro, GQ and RadiaCode-USB.
  - Unplug gives a clean `Detached` event with no crash.
  - Re-plug while locked shows the unlock hint.
  - Re-plug after unlock reconnects without user action.
  - Battery-drain notice shown.
- **Tests:**
  - parsers against `comm.md` and RFC examples;
  - fake serial (garbage, partial lines, `ERROR`, interrupted `;ERROR` datalog);
  - manual: FNIRSI GC-01 with Rad Pro, GMC-320/500, RC-110 USB on the Example Phone.

### WP-C: Classic SPP transport and the generic text-line driver
- **Scope:**
  - `BtSppTransport` (secure, then insecure fallback; bonded-device list; CDM association).
  - `LineGeigerDriver` with presets (MightyOhm, `CPS=/RATE=/BG=`, bare CPM, `$BNRDD`, Pocket Geiger) and a custom regex, plus a tube-factor table.
  - The same driver must also be reachable over USB serial and BLE NUS/HM-10.
- **Acceptance:**
  - Pairs with an HC-05 using PIN 1234.
  - Streams CPM to the UI and watch.
  - Reconnects after power-cycling the board.
  - A user-configured regex with a bad pattern gives a validation error, not a crash.
- **Tests:**
  - preset parsers (table-driven);
  - SPP loopback (fake socket streams);
  - manual: an ESP32-WROOM `BluetoothSerial` sketch.

### WP-D: LAN transport (lowest priority)
- **Scope:**
  - `TcpTransport` (KC761 :7601 reuses the WP-A protocol code);
  - `HttpPollTransport` (uRADMonitor `/j`, JSONPath-configurable ESP32);
  - NSD picker (`FLAG_SHOW_PICKER`), with manual IP as a fallback;
  - `ACCESS_LOCAL_NETWORK` request and denial UX;
  - optional `WifiNetworkSpecifier` "join detector AP" flow using `network.socketFactory`;
  - a narrow cleartext policy.
- **Acceptance:**
  - `ACCESS_LOCAL_NETWORK` is declared and requested only on API 37 and above.
  - The NSD picker path is gated on `SDK_INT >= 37`.
  - On API 36 and below, LAN works with INTERNET alone.
  - Works on a home LAN and on the phone's hotspot.
  - Permission denied shows a specific error.
  - Joining a detector AP keeps maps on mobile data.
  - Polling is no faster than the device allows (uRADMonitor 20 s or slower).
- **Tests:**
  - MockWebServer (OkHttp), a fake TCP server, and a permission-denied simulation via an injected socket factory.

### WP-E: Connect sheet and permissions UI for multiple transports
- **Scope:**
  - One Connect sheet with tabs or sections: Bluetooth (BLE + SPP), USB (attached devices, live via the attach receiver), Network (NSD picker plus manual), Simulator.
  - Per-transport permission rationale.
  - Generic-USB disambiguation dialog ("This USB serial chip is used by many devices — which one is it?").
  - Transport badge in the session header and on the share card.
  - CS/SK/EN strings.
- **Acceptance:**
  - Each transport is reachable within two taps.
  - No permission is requested until that transport is used.
  - TalkBack labels.
  - Screenshot tests for the empty, permission-denied, device-found and locked-USB states.
- **Tests:**
  - Compose UI tests with fake discovery sources.
  - Screenshot fixtures.

### WP-F: Spectrum over USB (optional)
- **Scope:**
  - Open Gamma Detector driver (`set out spectrum` / `read spectrum`, `read info` for FW).
  - shproto framer and driver (Atom Spectra / Atom-Nano / GS-MAX) using the MIT atomspectra-esp32 code as the reference. **No code from Impulse or BecqMoni** (GPL).
- **Acceptance:**
  - A spectrum appears in the existing spectrum view.
  - Channel count is inferred.
  - CRC failures are counted and logged in diagnostics.
- **Tests:**
  - shproto CRC and escape round-trip;
  - OGD line parser;
  - a 4096-channel stress test.

## 6. Legal and ToS notes
- Implementing a documented or observed wire protocol for interoperability is generally fine in the EU (Software Directive 2009/24/EC, Art. 6 allows decompilation for interoperability; the protocol itself is not copyrightable). Code is a different matter.
- **GPL-only sources** (Open Gamma Detector, Impulse, BecqMoni, GeigerLog, radexreader, gammascoututil, CurieFinder, MultiGeiger): read them for facts, write our own code, and do not paste code. Apache-2.0 is not compatible with GPL-2-only, and GPL-3 code would relicense the app.
- **Apache-2.0 (OpenRadiation) and MIT sources** (pygmc, radpro, ble2mqtt, atomfast-esp32, kc761-ha, cdump, usb-serial-for-android, bGeigie-Drive): reuse is fine with attribution and NOTICE entries.
- **KC761 manual:** the vendor PDF is not public, so do not redistribute it. kc761-ha's MIT transcription is the citable source. Its warnings about writes (calibration 0x64) apply.
- **GQ RFC:** "Distribution of this memo is unlimited."
- **Rad Pro:** MIT.
- **Firmware updates:** do **not** offer firmware update or bootloader commands (`START bootloader`, GQ `FACTORYRESET`, KC761 writes) for third-party devices. Read-only by default, with any device-changing command behind an explicit advanced toggle.
- **Trademarks:** "AtomFast", "KC761", "RadiaCode" and similar names may be used nominatively for compatibility only (atomfast-esp32's disclaimer is a good model).
