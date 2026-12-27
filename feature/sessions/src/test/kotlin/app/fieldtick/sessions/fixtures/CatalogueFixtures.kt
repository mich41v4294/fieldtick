package app.fieldtick.sessions.fixtures

import app.fieldtick.sessions.model.CatalogueItem
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.PhotoRef
import app.fieldtick.sessions.model.RockUi

/** Catalogue entries for tests: synthetic rocks with chosen net rate, σ, background, chain hint and site. */
object CatalogueFixtures {
    fun rock(
        id: Long, net: Double, sigma: Double = 0.05, bg: Boolean = true, model: String = "RC-110",
        hint: String? = null, confidence: String? = "MEDIUM", wallMs: Long = FakeData.at(2026, 12, 1, 10, 0) + id * 60_000,
        standard: Boolean = false, ratio: Double? = if (bg) 5.0 else null, durationS: Double = 90.0,
    ): RockUi {
        val k = 77.0
        return RockUi(
            id = id, findId = id, wallMs = wallMs, durationS = durationS, netMicroSvH = net, netMicroSvHSigma = sigma,
            grossCps = net * k + 10, netCps = net * k, netCpsSigma = sigma * k, backgroundCps = if (bg) 10.0 else 0.0,
            ratio = ratio, ratioSigma = ratio?.let { it * 0.05 }, contactMicroSvH = net + 0.14, deviceModel = model,
            deviceSerial = "$model-000001", cpsPerMicroSvH = k, settled = true, score = net,
            backgroundKnown = bg, protocolVersion = if (standard) 1 else null, compliant = standard,
            geometry = if (standard) "SPECIMEN" else null, isotopeHint = hint, hintConfidence = if (hint != null) confidence else null,
        )
    }

    fun item(
        id: Long, name: String = "Rock $id", net: Double = 1.0, sigma: Double = 0.05, bg: Boolean = true, model: String = "RC-110",
        hint: String? = null, site: String = "", photo: Boolean = false, wallMs: Long = FakeData.at(2026, 12, 1, 10, 0) + id * 60_000,
        note: String = "", uuid: String = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f%02x".format(id.toInt() and 0xff),
        observer: String? = null, originLabel: String? = null, lat: Double? = 50.3729, lon: Double? = 12.9186, isPrivate: Boolean = true,
        standard: Boolean = false, photoPath: String = "/photos/find_jachymov.jpg",
    ): CatalogueItem {
        val r = rock(id, net, sigma, bg, model, hint, wallMs = wallMs, standard = standard)
        val f = FindItem(
            id = id, uuid = uuid, name = name, note = note, wallMs = wallMs, lat = lat, lon = lon, peakDoseRate = net, peakCps = net * 77,
            ratio = r.ratio, photos = if (photo) listOf(PhotoRef(photoPath)) else emptyList(), rock = r,
            isPrivate = isPrivate, deviceModel = model, observer = observer, originLabel = originLabel, sessionName = site.ifBlank { null },
        )
        return CatalogueItem(f, r, linked = true, site = site)
    }

    /** A believable collection: six sites, every chain, photos and none, a rock without background, another detector. */
    fun demo(): List<CatalogueItem> = listOf(
        item(1, "Smolinec s autunitem", net = 1.84, sigma = 0.06, hint = "URANIUM", site = "Halda Jáchymov", photo = true, standard = true, note = "Žlutozelené povlaky, černá žilka."),
        item(2, "Uranová ruda – Vojna", net = 0.62, sigma = 0.04, hint = "URANIUM", site = "Příbram – Vojna", photo = true, photoPath = "/photos/find_vojna.jpg"),
        item(3, "Petrův vzorek – Krásno", net = 1.79, sigma = 0.09, hint = "URANIUM_THORIUM", site = "Horní Slavkov – Krásno", photo = true, photoPath = "/photos/find_petr.jpg", model = "RC-103", observer = "Petr", originLabel = "group:abc", standard = true),
        item(4, "Thorianit? – Smolník", net = 0.31, sigma = 0.05, hint = "THORIUM", site = "Smolník"),
        item(5, "Žula z lomu", net = 0.12, sigma = 0.04, hint = "POTASSIUM", site = "Halda Jáchymov", photo = true, photoPath = "/photos/find_jachymov_2.jpg"),
        item(6, "Žíla v lomu", net = 0.42, sigma = 0.05, hint = "THORIUM", site = "Halda Jáchymov"),
        item(7, "Bez pozadí", net = 0.55, sigma = 0.08, bg = false, site = ""),
        item(8, "Neznámý vzorek", net = 0.20, sigma = 0.05, hint = null, site = "Smolník", photo = true, photoPath = "/photos/find_petr.jpg"),
        item(9, "", net = 0.95, sigma = 0.21, hint = "URANIUM", site = "Příbram – Vojna"),
    )
}
