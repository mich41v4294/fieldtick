package app.fieldtick.safecast

import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.GateConfig
import app.fieldtick.community.data.Licence
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.community.data.RecordKind
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.community.data.SourceTexts
import app.fieldtick.map.Attribution
import app.fieldtick.safecast.data.SafecastRepository
import app.fieldtick.safecast.data.SafecastUrls

/**
 * Identity and policy of the Safecast source. Data: CC0 ("not legally required to attribute… it's a
 * nice thing to do", https://safecast.org/data/), credited anyway. "Safecast" is a registered
 * trademark: text credit only, no logo, no implied endorsement.
 */
object SafecastSourceInfo {
    const val ID = "safecast"

    val INFO = SourceInfo(
        id = ID,
        displayName = "Safecast",
        badge = "SC",
        domain = "api.safecast.org",
        homepage = SafecastUrls.HOME,
        attribution = Attribution("Radiation data © Safecast contributors, CC0", SafecastUrls.DATA_PAGE),
        licence = Licence("CC0 1.0", SafecastUrls.CC0),
        capabilities = setOf(Capability.POINTS, Capability.ROUTES, Capability.POINT_DETAILS, Capability.SEARCH),
        coverage = Coverage.Viewport(minZoom = SafecastRepository.MIN_ZOOM, maxItems = SafecastRepository.MAX_ITEMS, ttlMs = SafecastRepository.TTL_POINTS),
        pointShape = MarkerShape.HEXAGON,
        layerPrefix = "sc",
        texts = SourceTexts(
            description = R.string.sc_layer_desc,
            credit = R.string.sc_credit_note,
            legendPoint = R.string.sc_legend_point,
            introTitle = R.string.sc_intro_title,
            introBody = R.string.sc_intro_body,
            introRules = R.string.sc_intro_rules,
            filterNote = R.string.sc_filter_note,
            pointKind = R.string.sc_point_kind,
        ),
        // No published rate limit, but "the servers … have finite capacity … please be courteous".
        gate = GateConfig(maxConcurrent = 1, minIntervalMs = 1_000),
        enabledByDefault = false,
        pageUrl = { kind, id ->
            when (kind) {
                RecordKind.POINT -> SafecastUrls.measurementPage(id)
                RecordKind.ROUTE -> SafecastUrls.importPage(id)
                else -> SafecastUrls.HOME
            }
        },
        routeLineDashed = true,
    )
}
