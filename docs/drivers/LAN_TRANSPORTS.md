# LAN and Wi-Fi transports and drivers

FieldTick's vendor-neutral transport layer supports TCP streams and HTTP polling on a phone. The Android side is in `app/src/main/kotlin/app/fieldtick/lan`; the reusable polling and protocol code is in `core/detector-lan`. LAN drivers are read-only unless a driver explicitly implements a command.

## Shared Android behavior

- **Discovery and addressing.** Drivers can use mDNS/NSD where a matcher is available, or the user can enter a host, port or URL. Unknown devices are not automatically claimed merely because they are on the network.
- **Permissions.** On Android versions with local-network protection, the app requests `ACCESS_LOCAL_NETWORK` when a LAN connection needs it. A denied permission is reported as a link problem rather than an unexplained timeout.
- **Networking.** TCP and HTTP connections can use a user-selected network or the phone's hotspot. The session pauses reconnect attempts while the required LAN is unavailable.
- **Polling.** HTTP polling enforces a minimum period. Network loss, malformed responses and permission changes are surfaced through the normal detector diagnostics and watchdog.
- **Security.** User-entered HTTP endpoints are supported for local detectors; the app does not require a cloud account or an internet connection for the detector link.

## Generic JSON HTTP detector

Driver id: `json-http`; module: `core/detector-lan`.

The generic driver polls a user-configured HTTP or HTTPS JSON endpoint. It is intended for DIY monitors and gateways that do not have a dedicated FieldTick driver. The user supplies:

- `url` and `pollPeriodMs` (minimum 1,000 ms; default 5,000 ms);
- at least one of `cpmPath` or `cpsPath`;
- optional `doseRateMicroSvHPath`, `batteryPctPath` and `temperatureCPath` field mappings;
- `cpsPerMicroSvH` for the app's estimated-dose conversion and optional `nsdServiceType`.

Paths use the project's dot/JSONPath-style extractor. `GenericJsonHttpConfig.validate()` reports invalid URLs, periods, factors and paths for setup/import flows, and saved profiles use the `fieldtick.detector-config` v1 envelope. The app registers `GenericJsonHttpDriver()` with an explicit convenience template, not a detected vendor protocol: `http://127.0.0.1/status.json` and top-level `cpmPath = "cpm"` (`GenericJsonHttpConfig.DEFAULT_URL` / `DEFAULT_CPM_PATH`). This template is useful only for a gateway that already exposes that exact shape. A real endpoint with different fields must supply a saved profile through a configuration plugin or target; the URL alone does not change the field mapping. The driver advertises live count rate, diagnostics and firmware information, plus optional dose rate, battery and temperature only when the corresponding mapping is configured. It does not advertise spectra, device alarms or settings writes.

The driver is experimental and read-only. Readings depend on the endpoint, network availability and the correctness of the user's field mappings; a missing or invalid count field produces a diagnostic rather than a fabricated zero reading.

## uRADMonitor

Driver id: `uradmonitor`; module: `core/detector-lan`.

The uRADMonitor driver reads the local `GET /j` JSON endpoint used by A3, KIT1 and D stations. It maps CPM to cps, and exposes temperature, diagnostics and available software/hardware version information. Dose rate is derived from an estimated SBM-20-equivalent conversion factor and is labelled as estimated by the app.

The driver enforces a **20-second minimum polling period** on both the declared link and the Android HTTP transport. It can discover a matching `_http._tcp` service whose name contains `uradmonitor`; a manually entered address is also supported. It is experimental and read-only, and physical-station validation is still pending. Frequent polling can affect the station, so the minimum period must not be lowered.

## KC761 TCP

The KC761 driver also declares a TCP link, normally used with the detector's wired RJ45/PoE interface. It uses the same read-only KC761 protocol as BLE and defaults to TCP port **7601**. The user supplies the host and port; the KC761 driver does not claim an arbitrary LAN service through mDNS. See [KC761 driver](KC761.md) for framing, capabilities and hardware-verification notes.

KC761 remains experimental and read-only. BLE requires an MTU of at least 185; LAN requires network access. No writes, resets, alarms or time synchronization are advertised.

## References

- [Detector and transport survey](DETECTOR_AND_TRANSPORT_SURVEY.md): original LAN research, device formats and Android networking considerations.
- [Adding a detector](ADDING_A_DETECTOR.md): `LinkProfile.Tcp`, `LinkProfile.HttpPoll`, matchers and reconnect policies.
- [KC761 driver](KC761.md): the TCP protocol's shared implementation.
