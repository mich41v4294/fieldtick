package app.fieldtick.zhava

import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.CommunityPhoto
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.GateConfig
import app.fieldtick.community.data.Licence
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.community.data.SourceTexts
import app.fieldtick.map.Attribution
import app.fieldtick.zhava.data.ZhavaUrls

/** Identity and policy of the Žhavá místa source (a small volunteer-run server: ≤ 1 request/s, ≤ 2 in flight). */
object ZhavaSourceInfo {
    const val ID = "zhava"

    val INFO = SourceInfo(
        id = ID,
        displayName = "Žhavá místa",
        badge = "ŽM",
        domain = "zhavamista.cz",
        homepage = ZhavaUrls.SITE,
        attribution = Attribution("Data © Žhavá místa (zhavamista.cz) contributors, CC BY-NC", ZhavaUrls.SITE),
        licence = Licence("CC BY-NC", ZhavaUrls.SITE),
        capabilities = setOf(
            Capability.POINTS, Capability.ROUTES, Capability.STATIONS, Capability.SPECTRA,
            Capability.SEARCH, Capability.PHOTOS, Capability.POINT_DETAILS, Capability.AREAS,
        ),
        coverage = Coverage.Bulk,
        // Hexagon, not diamond: own finds use a diamond for the elevated band, so a community place must never look like one.
        pointShape = MarkerShape.HEXAGON,
        layerPrefix = "zm",
        texts = SourceTexts(
            description = R.string.zm_layer_desc,
            credit = R.string.zm_credit_note,
            legendPoint = R.string.zm_legend_point,
            introTitle = R.string.zm_intro_title,
            introBody = R.string.zm_intro_body,
            introRules = R.string.zm_intro_rules,
            filterNote = R.string.zm_filter_spectra_note,
        ),
        gate = GateConfig(maxConcurrent = 2, minIntervalMs = 1_000),
        enabledByDefault = false,
        photoHosts = setOf("zhavamista.cz"),
        pageUrl = { kind, id -> ZhavaUrls.pageFor(kind, id) },
        // Their image server resizes on the fly: a 600×400 copy while the detail loads.
        previewPhoto = { p -> p.thumbUrl?.let { t -> CommunityPhoto(t, p.imageUrl?.let { ZhavaUrls.resized(it, 600, 400) } ?: t) } },
    )
}
