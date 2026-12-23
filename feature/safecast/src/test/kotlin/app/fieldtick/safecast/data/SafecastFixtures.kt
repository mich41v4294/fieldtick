package app.fieldtick.safecast.data

/**
 * Hand-made fixtures in the shape of api.safecast.org answers, built from the documented field list
 * (`Measurement#serializable_hash` in github.com/Safecast/safecastapi app/models/measurement.rb) and
 * the documented examples on https://api.safecast.org/en-US/home. Invented values and places
 * (around a fictional spot near 49.70 N, 13.95 E); no real Safecast data was downloaded.
 */
object SafecastFixtures {
    /** Viewport answer: a bGeigie drive (cpm, no device), a manual µSv/h entry, legacy devices, junk. */
    val MEASUREMENTS = """
        [
          {"id":900001,"value":45,"height":null,"user_id":101,"unit":"cpm","device_id":null,"location_name":null,"original_id":null,
           "captured_at":"2021-05-04T10:15:05.000Z","devicetype_id":null,"sensor_id":null,"channel_id":null,"station_id":null,
           "measurement_import_id":51001,"latitude":49.7010,"longitude":13.9510},
          {"id":900002,"value":668.0,"height":null,"user_id":101,"unit":"cpm","device_id":null,"location_name":null,"original_id":null,
           "captured_at":"2021-05-04T10:15:10.000Z","devicetype_id":null,"sensor_id":null,"channel_id":null,"station_id":null,
           "measurement_import_id":51001,"latitude":49.7015,"longitude":13.9520},
          {"id":900003,"value":0.12,"height":100,"user_id":102,"unit":"usv","device_id":null,"location_name":"Fictional meadow",
           "original_id":900003,"captured_at":"2019/08/01 12:00:00 +0000","devicetype_id":null,"sensor_id":null,"channel_id":null,
           "station_id":null,"measurement_import_id":null,"latitude":49.6990,"longitude":13.9480},
          {"id":900004,"value":35,"height":null,"user_id":103,"unit":"cpm","device_id":5,"location_name":null,"original_id":null,
           "captured_at":"2018-01-02T08:00:00Z","devicetype_id":null,"sensor_id":null,"channel_id":null,"station_id":null,
           "measurement_import_id":null,"latitude":49.7020,"longitude":13.9550},
          {"id":900005,"value":120,"height":null,"user_id":104,"unit":"cpm","device_id":999,"location_name":null,"original_id":null,
           "captured_at":"2017-03-03T09:30:00Z","devicetype_id":null,"sensor_id":null,"channel_id":null,"station_id":null,
           "measurement_import_id":null,"latitude":49.7030,"longitude":13.9600},
          {"id":900006,"value":21.5,"height":null,"user_id":104,"unit":"celsius","device_id":null,"location_name":null,"original_id":null,
           "captured_at":"2017-03-03T09:30:00Z","devicetype_id":null,"sensor_id":null,"channel_id":null,"station_id":null,
           "measurement_import_id":null,"latitude":49.7030,"longitude":13.9600},
          {"id":900007,"value":40,"height":null,"user_id":105,"unit":"cpm","device_id":null,"location_name":null,"original_id":null,
           "captured_at":"2020-01-01T00:00:00Z","devicetype_id":null,"sensor_id":null,"channel_id":null,"station_id":null,
           "measurement_import_id":51002,"latitude":0.0,"longitude":0.0},
          {"id":900008,"value":-5,"height":null,"user_id":105,"unit":"cpm","device_id":null,"location_name":null,"original_id":null,
           "captured_at":"2020-01-01T00:00:00Z","devicetype_id":null,"sensor_id":null,"channel_id":null,"station_id":null,
           "measurement_import_id":51002,"latitude":49.70,"longitude":13.95},
          {"id":900009,"value":38,"height":null,"user_id":101,"unit":"cpm","device_id":null,"location_name":null,"original_id":null,
           "captured_at":"2021-05-04T10:20:00.000Z","devicetype_id":null,"sensor_id":null,"channel_id":null,"station_id":null,
           "measurement_import_id":51001,"latitude":50.5000,"longitude":15.5000},
          "not an object"
        ]
    """.trimIndent()

    /** The readings of import 51001 (a short drive). */
    val IMPORT_MEASUREMENTS = """
        [
          {"id":900001,"value":45,"unit":"cpm","device_id":null,"captured_at":"2021-05-04T10:15:05.000Z","measurement_import_id":51001,"latitude":49.7010,"longitude":13.9510},
          {"id":900002,"value":668,"unit":"cpm","device_id":null,"captured_at":"2021-05-04T10:15:10.000Z","measurement_import_id":51001,"latitude":49.7015,"longitude":13.9520},
          {"id":900010,"value":50,"unit":"cpm","device_id":null,"captured_at":"2021-05-04T10:16:05.000Z","measurement_import_id":51001,"latitude":49.7025,"longitude":13.9540}
        ]
    """.trimIndent()

    /** `/bgeigie_imports/51001.json` (column names from db/structure.sql `measurement_imports`). */
    val IMPORT = """
        {"id":51001,"user_id":101,"source":{"url":"/uploads/bgeigie_import/source/51001/drive.LOG"},"md5sum":"x","type":"BgeigieImport",
         "status":"done","measurements_count":3,"approved":true,"created_at":"2021-05-05T07:00:00.000Z","updated_at":"2021-05-05T07:00:00.000Z",
         "name":"Fictional valley drive","description":"Bike, sensor on the handlebar","lines_count":3,"credits":"Test Rider",
         "height":100,"orientation":null,"cities":"Fictional Town","subtype":"Drive","comment":null,"rejected":false}
    """.trimIndent()

    val IMPORT_SEARCH = """
        [
          {"id":51001,"name":"Fictional valley drive","cities":"Fictional Town","status":"done","approved":true,"rejected":false},
          {"id":51003,"name":"","cities":"","status":"done","approved":true,"rejected":false},
          {"id":51004,"name":"Rejected one","cities":"X","status":"done","approved":false,"rejected":true}
        ]
    """.trimIndent()
}
