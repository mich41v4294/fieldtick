# FieldTick Local Broadcast API (v1)

FieldTick can send local Android broadcast intents directly from its foreground survey service to automation apps such as **Tasker**, **MacroDroid**, **Automate**, or **Home Assistant Companion**.

Broadcasts are **disabled by default**. Enable them in **Settings › Integrations › Local Broadcast API**.

## Actions

| Action | Event | Rate limit |
|---|---|---|
| `app.fieldtick.action.READING` | `fieldtick.reading` v1 | Configurable (default 1 Hz) |
| `app.fieldtick.action.ALARM` | `fieldtick.alarm` v1 | **Immediate** (never rate-limited) |
| `app.fieldtick.action.SESSION` | `fieldtick.session` v1 | Immediate |
| `app.fieldtick.action.FIND` | `fieldtick.find` v1 (**off by default**) | Immediate |

## Extras

Every intent includes:

| Extra key | Type | Notes |
|---|---|---|
| `json` | `String` | Complete v1 JSON payload (see [SCHEMA.md](SCHEMA.md)) |
| `version` | `Int` | Always `1` for v1 |
| `timestamp` | `Long` | UTC epoch milliseconds |
| `doseRate_uSvh` | `Double` | Convenience extra (present on reading, alarm, find when known) |
| `countRate_cps` | `Double` | Convenience extra (present on reading, alarm, find when known) |
| `alarmLevel` | `String` | `none` \| `notice` \| `warning` \| `danger` \| `connection_lost` |

## Delivery modes

1. **Package allow-list (recommended)** — sends an explicit `Intent.setPackage(pkg)` to each app you add. Compliant with Android 14+ implicit-broadcast restrictions and prevents unintended apps from seeing readings.
2. **Open broadcast** — sends an implicit broadcast with `FLAG_INCLUDE_STOPPED_PACKAGES`. Any listening app can receive it. Note that Android 14+ restricts manifest-declared receivers for implicit broadcasts; dynamic receivers work normally.
3. **Custom permission** — sends a broadcast guarded by `app.fieldtick.permission.RECEIVE_DATA` (`protectionLevel="dangerous"`). Receiving apps must declare and be granted that permission.

## Tasker recipe

1. In FieldTick: **Settings › Integrations › Local Broadcast API**:
   - Enable local broadcasts.
   - Choose **Package allow-list** and add `net.dinglisch.android.taskerm`.
   - Enable **Alarms** (and **Readings** if desired).
2. In Tasker:
   - Create a new **Profile → Event → System → Intent Received**.
   - Action: `app.fieldtick.action.ALARM`
   - In the linked Task, read the convenience variables:
     - `%doserate_usvh` — dose rate (µSv/h)
     - `%alarmlevel` — `warning`, `danger`, `connection_lost`, …
     - `%json` — full v1 JSON payload (parse with Tasker's `JSON` action or JavaScriptlet).
3. Tap **Test broadcast** in FieldTick to verify delivery immediately.

## Home Assistant Companion recipe

Home Assistant Companion can listen for custom intents via its **Last Update** / **Intent** sensor (or forward via Tasker to HA webhooks):

1. In FieldTick: add `io.homeassistant.companion.android` (or `.minimal`) to **Allowed apps**.
2. In Home Assistant Companion: **Settings → Companion App → Manage Sensors → Last Intent** (or configure an automation trigger using `android.intent_received` events where supported).
3. For full, always-on multi-entity integration with historical graphs, **MQTT Auto-Discovery** ([MQTT.md](MQTT.md)) is recommended over broadcasts.

## Privacy reminder

- Detector serial numbers and coordinates are **excluded by default**.
- Finds are **off by default** and never broadcast unless explicitly enabled.
- Private finds are never implicitly broadcast, even when the Local Broadcast API's **Finds** switch is enabled. The **Share private finds via MQTT** privacy setting is MQTT-specific and does not change local broadcasts. For public finds, broadcast delivery follows only the Local Broadcast API's own **Finds** switch and payload privacy settings.
