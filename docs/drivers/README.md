# Detector drivers

One guide per detector family is linked from the table; the transport guides ([USB](USB_TRANSPORTS.md),
[LAN](LAN_TRANSPORTS.md)) are shared. To add a detector, see [Adding a detector](ADDING_A_DETECTOR.md); users send the facts as a capture ZIP, see the [capture format](CAPTURE_FORMAT.md).

<!-- BEGIN GENERATED: driver-index -->
Generated from the `*-driver-metadata.json` files beside the drivers; do not edit by hand. Run `./gradlew generateDocs` after changing a driver.

| Detector | Status | Transport | Access | Implemented | Guide |
|---|---|---|---|---|---|
| Atom (AtomFast / AtomSwift / AtomTag) | Supported | Bluetooth LE (BLE GATT) | read-only | Live count rate and device dose rate; Accumulated dose, battery and temperature; Diagnostics and firmware information | [ATOM.md](ATOM.md) |
| Atom Spectra (shproto) | Experimental | USB serial (USB OTG) | read/write | Live count rate; Gamma spectra and spectrum reset; Optional temperature, diagnostics and firmware information | [USB_TRANSPORTS.md](USB_TRANSPORTS.md) |
| Audio input | Experimental | Audio input (Android AudioRecord; wired pulses, microphone or USB audio interface) | read/write | Wired and acoustic pulse counting with dead-time correction and uncertainty; Interval counts and pulse events; Pulse-height spectra and spectrum reset with user calibration; Diagnostics and DSP version information | [AUDIO_INPUT.md](AUDIO_INPUT.md) |
| Generic JSON HTTP detector | Experimental | LAN / Wi-Fi (HTTP polling) | read-only | Live count rate; Optional dose rate, battery and temperature from JSON fields; Diagnostics and firmware information | [LAN_TRANSPORTS.md](LAN_TRANSPORTS.md) |
| GQ GMC | Supported | USB serial (USB OTG) | read-only | Live count rate and interval counts; Diagnostics and firmware information | [USB_TRANSPORTS.md](USB_TRANSPORTS.md) |
| KC761 (A / B / C / CN) | Experimental | Bluetooth LE (BLE GATT), LAN / Wi-Fi (TCP) | read-only | Live count rate and device dose rate; Battery, temperature, diagnostics and firmware information; On-demand gamma spectra when calibration is available | [KC761.md](KC761.md) |
| MultiGeiger | Supported | Bluetooth LE (BLE Heart Rate service) | read-only | Live CPM-derived count rate; Tube-specific estimated dose conversion; Diagnostics and firmware information | [MULTIGEIGER.md](MULTIGEIGER.md) |
| Open Gamma Detector | Experimental | USB serial (USB CDC) | read/write | Live count rate and interval counts; Gamma spectra and spectrum reset; Diagnostics and firmware information | [USB_TRANSPORTS.md](USB_TRANSPORTS.md) |
| Rad Pro | Supported | USB serial (USB OTG) | read-only | Live count rate and interval counts; Diagnostics and firmware information | [USB_TRANSPORTS.md](USB_TRANSPORTS.md) |
| RadiaCode (RC-101/102/103/103G/110) | Supported | Bluetooth LE (BLE GATT), USB bulk (vendor interface) | read/write | Live count rate, dose rate and accumulated dose; Spectra, resets, alarms, sound, vibration, display and locator controls; Time sync, diagnostics, firmware information, registers and settings backup | [RADIACODE.md](RADIACODE.md) |
| RadiaCode simulator | Supported (simulator) | Loopback BLE GATT (simulated; no hardware) | read/write | The RadiaCode protocol pipeline used by the hardware driver; Developer and onboarding simulations | [RADIACODE.md](RADIACODE.md) |
| Raysid | Supported | Bluetooth LE (BLE GATT) | read/write | Live count rate and device dose rate; battery, charging and temperature; Compressed spectra, spectrum and dose resets, device alarms, sound and vibration; Diagnostics, firmware information and RSSI; optional experimental reads | [RAYSID.md](RAYSID.md) |
| Safecast bGeigie | Supported | Bluetooth LE (BLE GATT) | read-only | Live CPM-derived count rate and exact five-second counts; Device GPS position, diagnostics and firmware information | [BGEIGIE.md](BGEIGIE.md) |
| ScintiCore | Supported | Bluetooth LE (BLE GATT, WIM), USB serial (DPU UART, without the WIM) | read/write | Live count rate, device dose rate and exact one-second counts; Battery and temperature; 4096-channel spectra, chunked transfer and spectrum reset; Sound/vibration control (mode-dependent), settings backup, confirmed energy-calibration restore; BLE click stream when enabled on the WIM, graceful power-off (WIM), diagnostics and firmware information | [SCINTICORE.md](SCINTICORE.md) |
| ScintiCore simulator | Experimental (simulator) | Loopback BLE GATT (simulated WIM protocol) | read/write | Simulated 1 Hz telemetry, config characteristics, MTU-paced chunked spectra, click stream and graceful power-off; Capability-gated app paths and developer tests | [SCINTICORE.md](SCINTICORE.md) |
| Text-line Geiger | Experimental | Classic Bluetooth SPP, USB serial (USB OTG), Bluetooth LE (BLE GATT) | read-only | Live count rate; Optional dose rate and interval counts from the configured profile; Diagnostics | [USB_TRANSPORTS.md](USB_TRANSPORTS.md) |
| uRADMonitor | Experimental | LAN / Wi-Fi (HTTP polling) | read-only | Live count rate; Temperature, diagnostics and firmware information | [LAN_TRANSPORTS.md](LAN_TRANSPORTS.md) |
<!-- END GENERATED: driver-index -->
