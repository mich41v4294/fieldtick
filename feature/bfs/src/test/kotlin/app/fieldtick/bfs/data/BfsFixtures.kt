package app.fieldtick.bfs.data

/**
 * Hand-made fixtures in the shape of the BfS WFS GeoJSON answer (documented property list, see [BfsJson]).
 * Invented ids, names and values around a fictional spot near 50.10 N, 12.20 E; no real BfS data.
 */
object BfsFixtures {
    val STATIONS = """
        {"type":"FeatureCollection","features":[
          {"type":"Feature","id":"odlinfo_odl_1h_latest.1","geometry":{"type":"Point","coordinates":[12.21,50.11]},
           "properties":{"id":"DEZ9001","kenn":"099990001","plz":"99001","name":"Testdorf","site_status":1,"site_status_text":"in Betrieb",
             "kid":1,"height_above_sea":432,"start_measure":"2027-01-01T21:00:00Z","end_measure":"2027-01-01T22:00:00Z",
             "value":0.111,"value_cosmic":0.044,"value_terrestrial":0.067,"unit":"µSv/h","validated":1,"nuclide":"Gamma-ODL-Brutto","duration":"1h"}},
          {"type":"Feature","id":"odlinfo_odl_1h_latest.2","geometry":{"type":"Point","coordinates":[12.19,50.09]},
           "properties":{"id":"DEZ9002","kenn":"099990002","plz":"99002","name":"Beispielstadt","site_status":2,"site_status_text":"defekt",
             "kid":1,"height_above_sea":310,"start_measure":"2027-01-01T20:00:00Z","end_measure":"2027-01-01T21:00:00Z",
             "value":0.52,"value_cosmic":0.05,"value_terrestrial":0.47,"unit":"µSv/h","validated":1,"nuclide":"Gamma-ODL-Brutto","duration":"1h"}},
          {"type":"Feature","id":"odlinfo_odl_1h_latest.3","geometry":{"type":"Point","coordinates":[12.25,50.12]},
           "properties":{"id":"DEZ9003","plz":null,"name":"Musterberg","site_status":1,"height_above_sea":null,
             "start_measure":"2027-01-01T21:00:00Z","end_measure":"2027-01-01T22:00:00Z",
             "value":1.8,"value_cosmic":null,"value_terrestrial":null,"unit":"µSv/h","validated":2,"duration":"1h"}},
          {"type":"Feature","id":"odlinfo_odl_1h_latest.4","geometry":{"type":"Point","coordinates":[12.2,50.1]},
           "properties":{"id":"DEZ9004","name":"No value","site_status":1,"value":null,"unit":"µSv/h","validated":1}},
          {"type":"Feature","id":"odlinfo_odl_1h_latest.5","geometry":{"type":"Point","coordinates":[15.0,45.0]},
           "properties":{"id":"DEZ9005","name":"Faraway","site_status":1,"value":0.09,"unit":"µSv/h","validated":1,
             "start_measure":"2027-01-01T21:00:00Z","end_measure":"2027-01-01T22:00:00Z"}},
          {"type":"Feature","id":"odlinfo_odl_1h_latest.6","geometry":null,"properties":{"id":"DEZ9006","value":0.1,"unit":"µSv/h"}}
        ]}
    """.trimIndent()
}
