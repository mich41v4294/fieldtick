package app.fieldtick.bfs

import app.fieldtick.bfs.data.BfsRepository
import app.fieldtick.bfs.data.BfsUrls
import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.GateConfig
import app.fieldtick.community.data.Licence
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.community.data.SourceTexts
import app.fieldtick.map.Attribution

/**
 * Identity and policy of the BfS ODL source. Data: Bundesamt für Strahlenschutz, "Datenlizenz Deutschland –
 * Namensnennung – Version 2.0" (BfS geoportal terms, GeoNutzV), credited as the licence asks. Text credit
 * only, no logo, no implied endorsement.
 */
object BfsSourceInfo {
    const val ID = "bfs"

    val INFO = SourceInfo(
        id = ID,
        displayName = "BfS ODL",
        badge = "ODL",
        domain = "odlinfo.bfs.de",
        homepage = BfsUrls.HOME,
        attribution = Attribution("© Bundesamt für Strahlenschutz (BfS), Datenlizenz Deutschland – Namensnennung – Version 2.0", BfsUrls.HOME),
        licence = Licence("Datenlizenz Deutschland – Namensnennung – Version 2.0", BfsUrls.LICENCE),
        capabilities = setOf(Capability.POINTS, Capability.POINT_DETAILS),
        coverage = Coverage.Viewport(minZoom = BfsRepository.MIN_ZOOM, maxItems = BfsRepository.MAX_ITEMS, ttlMs = BfsRepository.TTL_POINTS),
        pointShape = MarkerShape.SQUARE,
        layerPrefix = "bfs",
        texts = SourceTexts(
            description = R.string.bfs_layer_desc,
            credit = R.string.bfs_credit_note,
            legendPoint = R.string.bfs_legend_point,
            introTitle = R.string.bfs_intro_title,
            introBody = R.string.bfs_intro_body,
            introRules = R.string.bfs_intro_rules,
            filterNote = R.string.bfs_filter_note,
            pointKind = R.string.bfs_point_kind,
        ),
        // A public federal service without a published rate limit: one request at a time, well spaced.
        gate = GateConfig(maxConcurrent = 1, minIntervalMs = 2_000),
        enabledByDefault = false,
    )
}
