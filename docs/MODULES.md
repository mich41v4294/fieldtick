# Module graph

FieldTick is split into small Gradle modules: `:core:*` (pure Kotlin or Android libraries without screens),
`:feature:*` (screens and their logic), `:app` (the phone application) and `:wear` (the watch application).

<!-- BEGIN GENERATED: module-graph -->
Generated from `settings.gradle.kts` and the `api`/`implementation`/`compileOnly`/`runtimeOnly` project dependencies of each module (test-only and tools modules left out; a dependency that only some build configurations use is still listed). Do not edit by hand; run `./gradlew generateDocs`.

```mermaid
graph LR
  core_lang[":core:lang"]
  core_codec[":core:codec"]
  core_json[":core:json"]
  core_geo[":core:geo"]
  core_model[":core:model"]
  core_model --> core_codec
  core_model --> core_geo
  core_model --> core_lang
  core_appinfo[":core:appinfo"]
  core_net[":core:net"]
  core_terrain[":core:terrain"]
  core_terrain --> core_codec
  core_terrain --> core_model
  core_terrain --> core_net
  core_geosearch[":core:geosearch"]
  core_geosearch --> core_codec
  core_geosearch --> core_geo
  core_geosearch --> core_model
  core_geosearch --> core_net
  core_protocol[":core:protocol"]
  core_protocol --> core_codec
  core_detector[":core:detector"]
  core_detector --> core_codec
  core_detector --> core_model
  core_detector_testkit[":core:detector-testkit"]
  core_detector_testkit --> core_detector
  core_capture[":core:capture"]
  core_capture --> core_codec
  core_capture --> core_detector
  core_capture --> core_json
  core_detector_radiacode[":core:detector-radiacode"]
  core_detector_radiacode --> core_detector
  core_detector_radiacode --> core_protocol
  core_detector_scinticore[":core:detector-scinticore"]
  core_detector_scinticore --> core_detector
  core_detector_raysid[":core:detector-raysid"]
  core_detector_raysid --> core_detector
  core_detector_atom[":core:detector-atom"]
  core_detector_atom --> core_detector
  core_detector_kc761[":core:detector-kc761"]
  core_detector_kc761 --> core_detector
  core_detector_bgeigie[":core:detector-bgeigie"]
  core_detector_bgeigie --> core_detector
  core_detector_multigeiger[":core:detector-multigeiger"]
  core_detector_multigeiger --> core_detector
  core_detector_radpro[":core:detector-radpro"]
  core_detector_radpro --> core_detector
  core_detector_gqgmc[":core:detector-gqgmc"]
  core_detector_gqgmc --> core_detector
  core_detector_linegeiger[":core:detector-linegeiger"]
  core_detector_linegeiger --> core_detector
  core_detector_lan[":core:detector-lan"]
  core_detector_lan --> core_detector
  core_detector_lan --> core_net
  core_detector_opengamma[":core:detector-opengamma"]
  core_detector_opengamma --> core_detector
  core_detector_shproto[":core:detector-shproto"]
  core_detector_shproto --> core_detector
  core_signal[":core:signal"]
  core_signal --> core_model
  core_alarms[":core:alarms"]
  core_alarms --> core_model
  core_export[":core:export"]
  core_export --> core_codec
  core_export --> core_model
  core_designsystem[":core:designsystem"]
  core_designsystem --> core_model
  core_audiologic[":core:audiologic"]
  core_audiologic --> core_model
  core_audiopulse[":core:audiopulse"]
  core_audiopulse --> core_lang
  core_audiopulse_android[":core:audiopulse-android"]
  core_audiopulse_android --> core_android
  core_audiopulse_android --> core_audiopulse
  core_audiopulse_android --> core_detector
  core_audio[":core:audio"]
  core_audio --> core_android
  core_audio --> core_audiologic
  core_prefs[":core:prefs"]
  core_data[":core:data"]
  core_data --> core_codec
  core_data --> core_detector
  core_data --> core_group
  core_data --> core_location
  core_data --> core_model
  core_android[":core:android"]
  core_android --> core_model
  core_location[":core:location"]
  core_location --> core_android
  core_location --> core_geo
  core_location --> core_model
  feature_map[":feature:map"]
  feature_map --> core_android
  feature_map --> core_codec
  feature_map --> core_designsystem
  feature_map --> core_export
  feature_map --> core_json
  feature_map --> core_model
  feature_map --> core_net
  feature_map --> core_prefs
  feature_live[":feature:live"]
  feature_live --> core_designsystem
  feature_live --> core_model
  feature_spectrum[":feature:spectrum"]
  feature_spectrum --> core_designsystem
  feature_spectrum --> core_model
  feature_spectrum --> core_signal
  feature_sessions[":feature:sessions"]
  feature_sessions --> core_data
  feature_sessions --> core_designsystem
  feature_sessions --> core_export
  feature_sessions --> core_location
  feature_sessions --> core_model
  feature_sessions --> core_qr
  feature_sessions --> core_signal
  feature_settings[":feature:settings"]
  feature_settings --> core_codec
  feature_settings --> core_designsystem
  feature_settings --> core_model
  feature_community[":feature:community"]
  feature_community --> core_codec
  feature_community --> core_designsystem
  feature_community --> core_location
  feature_community --> core_model
  feature_community --> core_net
  feature_community --> core_prefs
  feature_community --> feature_map
  feature_community --> feature_sessions
  feature_community_testkit[":feature:community-testkit"]
  feature_community_testkit --> feature_community
  feature_community_testkit --> feature_map
  feature_zhava[":feature:zhava"]
  feature_zhava --> core_designsystem
  feature_zhava --> core_export
  feature_zhava --> core_json
  feature_zhava --> core_location
  feature_zhava --> core_model
  feature_zhava --> feature_community
  feature_zhava --> feature_map
  feature_safecast[":feature:safecast"]
  feature_safecast --> core_json
  feature_safecast --> feature_community
  feature_safecast --> feature_map
  feature_bfs[":feature:bfs"]
  feature_bfs --> core_json
  feature_bfs --> feature_community
  feature_bfs --> feature_map
  feature_detectorinfo[":feature:detectorinfo"]
  feature_detectorinfo --> core_designsystem
  feature_detectorinfo --> core_detector
  feature_audiopulse[":feature:audiopulse"]
  feature_audiopulse --> core_audiopulse
  feature_audiopulse --> core_designsystem
  feature_audiopulse --> feature_settings
  feature_importer[":feature:importer"]
  feature_importer --> core_data
  feature_importer --> core_designsystem
  feature_importer --> core_detector
  feature_importer --> core_export
  feature_importer --> core_model
  feature_linegeiger[":feature:linegeiger"]
  feature_linegeiger --> core_designsystem
  feature_linegeiger --> core_detector_linegeiger
  feature_linegeiger --> feature_settings
  feature_group[":feature:group"]
  feature_group --> core_designsystem
  feature_group --> core_model
  feature_group --> core_qr
  core_drive[":core:drive"]
  core_drive --> core_android
  core_drive --> core_appinfo
  core_drive --> core_codec
  core_drive --> core_data
  core_drive --> core_drive_api
  core_drive --> core_json
  core_drive --> core_net
  core_drive --> core_prefs
  core_drive_api[":core:drive-api"]
  core_drive_api --> core_data
  core_integration_schema[":core:integration-schema"]
  core_integration_schema --> core_codec
  core_integration_schema --> core_geo
  core_integration_mqtt[":core:integration-mqtt"]
  core_integration_mqtt --> core_codec
  core_integration_mqtt --> core_integration_schema
  core_integration_mqtt --> core_lang
  core_wearbridge[":core:wearbridge"]
  core_wearbridge --> core_model
  core_brother[":core:brother"]
  core_car[":core:car"]
  core_car --> core_audiologic
  core_car --> core_export
  core_car --> core_model
  core_qr[":core:qr"]
  core_qr --> core_android
  core_qr --> core_brother
  core_qr --> core_codec
  core_spake2[":core:spake2"]
  core_group[":core:group"]
  core_group --> core_codec
  core_group --> core_geo
  core_group --> core_model
  core_group --> core_spake2
  core_group_transport_nearby[":core:group-transport-nearby"]
  core_group_transport_nearby --> core_group
  core_group_transport_nearby --> core_lang
  core_group_transport_lan[":core:group-transport-lan"]
  core_group_transport_lan --> core_android
  core_group_transport_lan --> core_group
  core_group_transport_lan --> core_lang
  core_adb[":core:adb"]
  core_adb --> core_spake2
  core_fuzz[":core:fuzz"]
  app[":app"]
  app --> core_adb
  app --> core_alarms
  app --> core_android
  app --> core_appinfo
  app --> core_audio
  app --> core_audiopulse
  app --> core_audiopulse_android
  app --> core_capture
  app --> core_car
  app --> core_codec
  app --> core_data
  app --> core_designsystem
  app --> core_detector
  app --> core_detector_atom
  app --> core_detector_bgeigie
  app --> core_detector_gqgmc
  app --> core_detector_kc761
  app --> core_detector_lan
  app --> core_detector_linegeiger
  app --> core_detector_multigeiger
  app --> core_detector_opengamma
  app --> core_detector_radiacode
  app --> core_detector_radpro
  app --> core_detector_raysid
  app --> core_detector_scinticore
  app --> core_detector_shproto
  app --> core_drive
  app --> core_drive_api
  app --> core_export
  app --> core_geosearch
  app --> core_group
  app --> core_group_transport_lan
  app --> core_group_transport_nearby
  app --> core_integration_mqtt
  app --> core_integration_schema
  app --> core_location
  app --> core_model
  app --> core_net
  app --> core_prefs
  app --> core_qr
  app --> core_signal
  app --> core_terrain
  app --> core_wearbridge
  app --> feature_audiopulse
  app --> feature_bfs
  app --> feature_community
  app --> feature_detectorinfo
  app --> feature_group
  app --> feature_importer
  app --> feature_linegeiger
  app --> feature_live
  app --> feature_map
  app --> feature_safecast
  app --> feature_sessions
  app --> feature_settings
  app --> feature_spectrum
  app --> feature_zhava
  wear[":wear"]
  wear --> core_android
  wear --> core_appinfo
  wear --> core_audiologic
  wear --> core_prefs
  wear --> core_wearbridge
  wear_watchface[":wear-watchface"]
```

| Module | Depends on |
|---|---|
| `:core:lang` | none |
| `:core:codec` | none |
| `:core:json` | none |
| `:core:geo` | none |
| `:core:model` | `:core:codec`, `:core:geo`, `:core:lang` |
| `:core:appinfo` | none |
| `:core:net` | none |
| `:core:terrain` | `:core:codec`, `:core:model`, `:core:net` |
| `:core:geosearch` | `:core:codec`, `:core:geo`, `:core:model`, `:core:net` |
| `:core:protocol` | `:core:codec` |
| `:core:detector` | `:core:codec`, `:core:model` |
| `:core:detector-testkit` | `:core:detector` |
| `:core:capture` | `:core:codec`, `:core:detector`, `:core:json` |
| `:core:detector-radiacode` | `:core:detector`, `:core:protocol` |
| `:core:detector-scinticore` | `:core:detector` |
| `:core:detector-raysid` | `:core:detector` |
| `:core:detector-atom` | `:core:detector` |
| `:core:detector-kc761` | `:core:detector` |
| `:core:detector-bgeigie` | `:core:detector` |
| `:core:detector-multigeiger` | `:core:detector` |
| `:core:detector-radpro` | `:core:detector` |
| `:core:detector-gqgmc` | `:core:detector` |
| `:core:detector-linegeiger` | `:core:detector` |
| `:core:detector-lan` | `:core:detector`, `:core:net` |
| `:core:detector-opengamma` | `:core:detector` |
| `:core:detector-shproto` | `:core:detector` |
| `:core:signal` | `:core:model` |
| `:core:alarms` | `:core:model` |
| `:core:export` | `:core:codec`, `:core:model` |
| `:core:designsystem` | `:core:model` |
| `:core:audiologic` | `:core:model` |
| `:core:audiopulse` | `:core:lang` |
| `:core:audiopulse-android` | `:core:android`, `:core:audiopulse`, `:core:detector` |
| `:core:audio` | `:core:android`, `:core:audiologic` |
| `:core:prefs` | none |
| `:core:data` | `:core:codec`, `:core:detector`, `:core:group`, `:core:location`, `:core:model` |
| `:core:android` | `:core:model` |
| `:core:location` | `:core:android`, `:core:geo`, `:core:model` |
| `:feature:map` | `:core:android`, `:core:codec`, `:core:designsystem`, `:core:export`, `:core:json`, `:core:model`, `:core:net`, `:core:prefs` |
| `:feature:live` | `:core:designsystem`, `:core:model` |
| `:feature:spectrum` | `:core:designsystem`, `:core:model`, `:core:signal` |
| `:feature:sessions` | `:core:data`, `:core:designsystem`, `:core:export`, `:core:location`, `:core:model`, `:core:qr`, `:core:signal` |
| `:feature:settings` | `:core:codec`, `:core:designsystem`, `:core:model` |
| `:feature:community` | `:core:codec`, `:core:designsystem`, `:core:location`, `:core:model`, `:core:net`, `:core:prefs`, `:feature:map`, `:feature:sessions` |
| `:feature:community-testkit` | `:feature:community`, `:feature:map` |
| `:feature:zhava` | `:core:designsystem`, `:core:export`, `:core:json`, `:core:location`, `:core:model`, `:feature:community`, `:feature:map` |
| `:feature:safecast` | `:core:json`, `:feature:community`, `:feature:map` |
| `:feature:bfs` | `:core:json`, `:feature:community`, `:feature:map` |
| `:feature:detectorinfo` | `:core:designsystem`, `:core:detector` |
| `:feature:audiopulse` | `:core:audiopulse`, `:core:designsystem`, `:feature:settings` |
| `:feature:importer` | `:core:data`, `:core:designsystem`, `:core:detector`, `:core:export`, `:core:model` |
| `:feature:linegeiger` | `:core:designsystem`, `:core:detector-linegeiger`, `:feature:settings` |
| `:feature:group` | `:core:designsystem`, `:core:model`, `:core:qr` |
| `:core:drive` | `:core:android`, `:core:appinfo`, `:core:codec`, `:core:data`, `:core:drive-api`, `:core:json`, `:core:net`, `:core:prefs` |
| `:core:drive-api` | `:core:data` |
| `:core:integration-schema` | `:core:codec`, `:core:geo` |
| `:core:integration-mqtt` | `:core:codec`, `:core:integration-schema`, `:core:lang` |
| `:core:wearbridge` | `:core:model` |
| `:core:brother` | none |
| `:core:car` | `:core:audiologic`, `:core:export`, `:core:model` |
| `:core:qr` | `:core:android`, `:core:brother`, `:core:codec` |
| `:core:spake2` | none |
| `:core:group` | `:core:codec`, `:core:geo`, `:core:model`, `:core:spake2` |
| `:core:group-transport-nearby` | `:core:group`, `:core:lang` |
| `:core:group-transport-lan` | `:core:android`, `:core:group`, `:core:lang` |
| `:core:adb` | `:core:spake2` |
| `:core:fuzz` | none |
| `:app` | `:core:adb`, `:core:alarms`, `:core:android`, `:core:appinfo`, `:core:audio`, `:core:audiopulse`, `:core:audiopulse-android`, `:core:capture`, `:core:car`, `:core:codec`, `:core:data`, `:core:designsystem`, `:core:detector`, `:core:detector-atom`, `:core:detector-bgeigie`, `:core:detector-gqgmc`, `:core:detector-kc761`, `:core:detector-lan`, `:core:detector-linegeiger`, `:core:detector-multigeiger`, `:core:detector-opengamma`, `:core:detector-radiacode`, `:core:detector-radpro`, `:core:detector-raysid`, `:core:detector-scinticore`, `:core:detector-shproto`, `:core:drive`, `:core:drive-api`, `:core:export`, `:core:geosearch`, `:core:group`, `:core:group-transport-lan`, `:core:group-transport-nearby`, `:core:integration-mqtt`, `:core:integration-schema`, `:core:location`, `:core:model`, `:core:net`, `:core:prefs`, `:core:qr`, `:core:signal`, `:core:terrain`, `:core:wearbridge`, `:feature:audiopulse`, `:feature:bfs`, `:feature:community`, `:feature:detectorinfo`, `:feature:group`, `:feature:importer`, `:feature:linegeiger`, `:feature:live`, `:feature:map`, `:feature:safecast`, `:feature:sessions`, `:feature:settings`, `:feature:spectrum`, `:feature:zhava` |
| `:wear` | `:core:android`, `:core:appinfo`, `:core:audiologic`, `:core:prefs`, `:core:wearbridge` |
| `:wear-watchface` | none |
<!-- END GENERATED: module-graph -->
