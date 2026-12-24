# FieldTick MQTT & Home Assistant Auto-Discovery (v1)

FieldTick publishes live radiation data, alarms, status, and optional finds/location to any MQTT 3.1.1 or MQTT 5.0 broker using the HiveMQ MQTT client (Apache-2.0).

MQTT is **disabled by default**. Configure it in **Settings › Integrations › MQTT & Home Assistant**.

## Security & privacy

- **TLS modes**: System CA (default), Custom CA PEM certificate, Leaf SHA-256 certificate pinning (ideal for self-signed LAN brokers), or plaintext (shows a warning).
- **Encrypted credentials**: username, password, and custom CA PEM are encrypted with an **Android Keystore AES-256-GCM** key and stored in `noBackupFilesDir/integrations/mqtt_credentials.bin`, excluded from Android cloud backups, device transfer, and FieldTick backup ZIPs.
- **Privacy by default**: detector serials and GPS coordinates are excluded unless explicitly opted in. Location coarsening defaults to a **500 m grid**. Finds are off by default. Finds already marked private are additionally excluded unless **Settings › Sharing & privacy › Share private finds via MQTT** is enabled; this privacy opt-in is required in addition to the MQTT **Finds** switch.
- **Android 17+ (`ACCESS_LOCAL_NETWORK`)**: connecting to LAN brokers (e.g. `homeassistant.local` or `192.168.1.x`) requires the Local Network runtime permission; Settings › Integrations prompts you when needed.

The private-find privacy switch is MQTT-specific. A rejected private find produces no find or find-location payload and does not trigger discovery from that event. When sharing is enabled, the find note is included in the find payload, while coordinates remain subject to the MQTT **Include location** switch and coarsening rules. Broker availability continues to use the retained `online`/`offline` topic, and Home Assistant entities retain their normal `payload_not_available` (`offline`) behavior.

## Topic layout

Default base topic: `fieldtick/<phone-device-id>` (configurable). Detector IDs are privacy-safe salted hashes (`<driver>_<model>_<8-hex>`), never raw serial numbers.

| Topic | Retained | QoS | Payload |
|---|---|---|---|
| `<base>/availability` | Yes | 1 | `"online"` / `"offline"` (LWT) |
| `<base>/detector/<id>/reading` | Configurable | 0/1 | `fieldtick.reading` v1 JSON |
| `<base>/detector/<id>/status` | Configurable | 0/1 | `{ link, readingStale, alarmLevel, alarmActive, battery_pct?, charging?, temperature_C?, sessionId?, timestamp, timestampMs }` |
| `<base>/detector/<id>/alarm` | **No** | 1 | `fieldtick.alarm` v1 JSON (always immediate) |
| `<base>/session` | Configurable | 0/1 | `fieldtick.session` v1 JSON |
| `<base>/detector/<id>/find` | Configurable | 0/1 | `fieldtick.find` v1 JSON (MQTT Finds and, for private finds, the privacy opt-in) |
| `<base>/detector/<id>/location` | Configurable | 0/1 | `{ latitude, longitude, gps_accuracy? }` (opt-in only, coarsened) |

## Home Assistant Auto-Discovery

With prefix `homeassistant` (configurable), FieldTick registers:

- One **bridge device** (`FieldTick`) with `bridge_connected` (`binary_sensor`, `device_class: connectivity`).
- One **device per detector**, linked via `via_device` to the phone bridge:
  - `dose_rate` (`sensor`, `µSv/h`, `state_class: measurement`, `icon: mdi:radioactive`, **no `device_class`** — HA has no valid dose-rate device class)
  - `count_rate` (`sensor`, `cps`, `state_class: measurement`, `icon: mdi:pulse`)
  - `session_dose` (`sensor`, `µSv`, `state_class: measurement` — see rationale below)
  - `ratio_bg` (`sensor`, `×`, `state_class: measurement`)
  - `sigma` (`sensor`, `σ`, `state_class: measurement`)
  - `alarm_level` (`sensor`, `device_class: enum`, options: `none`, `notice`, `warning`, `danger`, `connection_lost`)
  - `battery` (`sensor`, `device_class: battery`, `%`, diagnostic)
  - `temperature` (`sensor`, `device_class: temperature`, `°C`, diagnostic)
  - `connectivity` (`binary_sensor`, `device_class: connectivity`, diagnostic)
  - `alarm_active` (`binary_sensor`, `device_class: safety`)
  - `last_find` (`sensor`, `µSv/h`) — only when **Finds** are opted in; private finds also require the privacy opt-in
  - `location` (`device_tracker`, `source_type: gps`) — only when **Location** is opted in

### Why `session_dose` uses `state_class: measurement`

FieldTick integrates dose per survey session and resets `dose_uSv` back to `0` at the start of every new survey. In Home Assistant Recorder, `state_class: total_increasing` interprets drops as counter rollovers and adds the previous total onto the long-term sum, while `state_class: total` requires a monotonic `last_reset` timestamp on every message. Using `state_class: measurement` accurately reflects the current survey's integrated dose without corrupting long-term statistics.

### Birth re-publish & clean removal

- FieldTick subscribes to `<prefix>/status` and automatically re-publishes discovery configs whenever Home Assistant publishes `"online"`.
- Every sensor sets `expire_after` (default `120 s`) so stale readings turn `unavailable` rather than freezing.
- Toggling discovery off or tapping **Forget HA entities & credentials** publishes empty retained config payloads to cleanly delete every entity from Home Assistant.

## Mosquitto TLS setup example

```conf
# /etc/mosquitto/conf.d/fieldtick.conf
listener 8883
cafile /etc/mosquitto/certs/ca.crt
certfile /etc/mosquitto/certs/server.crt
keyfile /etc/mosquitto/certs/server.key
allow_anonymous false
password_file /etc/mosquitto/passwd
```

For a self-signed broker certificate, either paste `ca.crt` into **Custom CA certificate** in FieldTick, or compute its SHA-256 fingerprint and use **Pinned SHA-256 fingerprint**:

```sh
openssl x509 -in server.crt -noout -fingerprint -sha256
```

## Home Assistant dashboard card YAML

Entity IDs are generated from the detector's driver, model and privacy-safe hash. The RadiaCode IDs below are only one example; replace them with the IDs shown in Home Assistant for your detector.

```yaml
type: entities
title: FieldTick
entities:
  - entity: sensor.radiacode_rc_110_dose_rate
  - entity: sensor.radiacode_rc_110_count_rate
  - entity: sensor.radiacode_rc_110_background_ratio
  - entity: sensor.radiacode_rc_110_significance
  - entity: sensor.radiacode_rc_110_session_dose
  - entity: sensor.radiacode_rc_110_alarm_level
  - entity: binary_sensor.radiacode_rc_110_alarm_active
  - entity: sensor.radiacode_rc_110_battery
```

## Home Assistant automation YAML (high alarm notification)

```yaml
alias: FieldTick high radiation alarm
trigger:
  - platform: state
    entity_id: sensor.radiacode_rc_110_alarm_level
    to:
      - warning
      - danger
action:
  - service: notify.mobile_app_phone
    data:
      title: "FieldTick alarm: {{ trigger.to_state.state | upper }}"
      message: >
        Dose rate: {{ states('sensor.radiacode_rc_110_dose_rate') }} µSv/h
        ({{ states('sensor.radiacode_rc_110_significance') }} σ)
mode: single
```
