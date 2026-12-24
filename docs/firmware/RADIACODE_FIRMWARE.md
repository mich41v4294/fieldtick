# RadiaCode firmware: what FieldTick does and doesn't do

Status: 2026-12-24. Decision: **read-only firmware information plus a hand-off to the official app. FieldTick never flashes, updates or downgrades RadiaCode firmware.** The driver overview and hardware-verification checklist are in [the RadiaCode driver guide](../drivers/RADIACODE.md).

## Conclusion

| Option | Verdict | Why |
|---|---|---|
| Read firmware/boot loader versions, signature and flash "public" area | **Implemented** (`core/protocol` `Diagnostics.kt`, "Detector details" screen) | The official app sends exactly these reads when it connects; formats are documented by MIT-licensed sources. |
| BLE module firmware (`SYS_FW_VER_BT`) | **Not read yet** | The address is unconfirmed; see the details below. |
| "A newer firmware may be available" | **Implemented** as a bundled, hand-maintained table (`RadiacodeModels.latestKnown`) | radiacode.com has no machine-readable feed and its terms forbid automated use, so nothing is scraped; we link to the changelog instead. |
| Update via the official app | **Implemented hand-off** (`FirmwareUpdatePath.VendorApp`, `OfficialAppLauncher`, `HandOffPolicy`) | The vendor app updates over BLE (boot loader ≥ 4.0) or USB OTG (older). FieldTick must release the single BLE link first. |
| Flash/downgrade from FieldTick | **Not implemented, not planned** | See below. `FirmwareManager` exists in the API but no RadiaCode implementation will be written. |

## Why no in-app flashing

1. **No public protocol.** No open-source client implements a write, erase, update-mode or transfer command. That includes cdump/radiacode, radiacode.js, mkgeiger/RadiaCode, qtradiacode, radiacode-tools, BecqMoni, ha-radiacode and others. cdump only *names* `FW_IMAGE_GET_INFO` (0x0012), `RD_FLASH` (0x081C) and `RD_HW_CONFIG` (0x0807). The one public HCI trace of the official Android app (r00tat/ffn-hydrantenmap, RC-103, FW 4.14) contains only connect-time reads, no update traffic.
2. **Images exist only inside the vendor apps.** Each model has its own image in an obfuscated container (PhytonUtils docs: "Phyton"/"AlmaCode" container, per-block ARX cipher with embedded keys, LZSS, MPEG-2 CRC). They are vendor-copyrighted and not offered for download. Bundling or extracting them is not acceptable for an Apache-2.0 app.
3. **The boot loader verifies.** Its status codes include `SignEr`, `InvalidCRC`, `InvalidKeyNumb`, `InvalidSign` and `RdpErr`. A third-party flasher would have to reproduce the vendor's container exactly, and a mismatch can leave the device in boot loader mode.
4. **Failure needs a service centre.** The manual says: "Interrupting the firmware update may cause device failure. To restore operation, contact the service center." Boot-loader mode shows as continuous vibration with the blue LED on. No user recovery procedure is published.
5. **No official downgrade.** The vendor apps only offer newer versions. The 4.10 notes warn that settings, including calibration, can reset across updates.

Reconsider only if the manufacturer publishes an update protocol and grants permission. Even then, start with per-model and hardware-revision guards and `FirmwareUpdateGuard`.

## What the details screen shows (all read-only)

- `GET_VERSION`: application version and build date; boot loader version and build date. "Bluetooth update possible" means boot loader major ≥ 4; otherwise USB OTG is needed.
- `FW_SIGNATURE`: CRC, file name (e.g. `rc-110.bin`) and ID string (cdump layout).
- `SYS_FW_VER_BT` (the BLE module firmware): **not read yet.** The official app reads it, but the address is unconfirmed: cdump and radiacode.js write `0xFFFF010`, while the write-ups say `0xFFFF0010`, and no raw capture settles it. `readBluetoothFirmwareRaw()` exists, but nothing calls it until a hardware capture confirms the address.
- `RD_FLASH` area 1: product name, target file, USB VID:PID, manufacturer, target ID, boot signature and product serial. The serial is marked sensitive and left out of exports and share images. The reply is masked with a Borland `rand()` stream; the layout was reimplemented from the PhytonUtils (MIT) documentation and no code was copied.
- `FW_IMAGE_GET_INFO`: 16 raw bytes, labelled "meaning unverified". It is unknown whether this describes the running image or a staged one.
- `RD_HW_CONFIG`: raw bytes.
- Advisories: below 4.14, "update recommended" (the vendor fixed the dose calculation in 4.14); below 4.8, unsupported by the protocol layer.

## Hand-off flow

1. Take a `DetectorCommand.ReadSettingsSnapshot`: calibration A0–A2, alarm levels, sound, vibration and display settings, plus identity. Store it locally; the user may share it.
2. Release the detector: disconnect and pause auto-reconnect (`HandOffPolicy`).
3. Show the precautions: charged or on power, phone nearby, don't interrupt, USB OTG for boot loaders below 4.0, and settings may reset.
4. Launch `com.almacode.radiacode`. If it isn't installed, open the Play Store, then https://radiacode.com/downloads.
5. When the user returns: reconnect, re-read versions, invalidate anything cached on the application build string, and diff a fresh snapshot against the saved one. Offer one-tap restore of thresholds and settings; restoring calibration needs an extra confirmation.

## Sources

- RadiaCode 100-series manual (firmware 4.15+), pp. 67–68: https://radiacode.com/downloads
- RadiaCode changelog: https://www.radiacode.com/changelog
- RadiaCode knowledge base, "Downloading software and updating firmware": https://radiacode.com/knowledge/downloading-software-and-updating-firmware-for-radiacode
- cdump/radiacode (MIT): command, VS and VSFR ids, `fw_version`, `fw_signature`, `hw_serial_number`
- 303Bryan/ha-radiacode (MIT): 4.15 build table, diagnostics registers, `docs/firmware-415-beta-2026-11-01.md`
- WeebDataHoarder/PhytonUtils (MIT): `RD_FLASH` area layout, `FlashStatus` codes, container format docs (facts only)
- r00tat/ffn-hydrantenmap, `docs/plans/2026-04-21-radiacode-protocol-findings.md`: the official app's connect sequence (facts only)
- Not used, because of their licences: SCIEN-00/RadiacodeCompanion (GPL-3.0), ngxyzaudax/radiacode-lib (AGPL-3.0), darkmatter2222/Open-RadiaCode-Android (no licence) and darkmatter2222/radiacode-firmware (repository gone, licence unverifiable)
