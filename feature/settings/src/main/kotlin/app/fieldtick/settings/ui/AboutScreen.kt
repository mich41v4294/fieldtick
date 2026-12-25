@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.settings.AboutActions
import app.fieldtick.settings.AboutUiState
import app.fieldtick.settings.R
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group

/** One open-source component or data source that requires a notice. */
data class LicenseNotice(
    val name: String,
    val holder: String,
    /** SPDX-style licence name, or a localised phrase via [licenseRes] when [license] is null. */
    val license: String?,
    @StringRes val usage: Int,
    val url: String,
    @StringRes val licenseRes: Int = 0,
)

/**
 * Notices for code, knowledge and data FieldTick uses. Keep in sync with NOTICE and with the
 * map attributions in :feature:map (BaseMaps.kt for the tile providers, LidarLayer.kt for the
 * national LIDAR/terrain sources).
 */
val OpenSourceNotices: List<LicenseNotice> = listOf(
    LicenseNotice("cdump/radiacode", "© cdump", "MIT", R.string.about_use_protocol, "https://github.com/cdump/radiacode"),
    LicenseNotice("ha-radiacode", "© 2025 Bryan Fleming", "MIT", R.string.about_use_fw415, "https://github.com/303Bryan/ha-radiacode"),
    LicenseNotice("MapLibre Native", "© MapLibre contributors", "BSD 2-Clause", R.string.about_use_map_rendering, "https://github.com/maplibre/maplibre-native"),
    LicenseNotice("OpenFreeMap", "OpenFreeMap, © OpenMapTiles", null, R.string.about_use_tiles, "https://openfreemap.org", licenseRes = R.string.about_license_attribution_free),
    LicenseNotice("OpenStreetMap", "© OpenStreetMap contributors", "ODbL 1.0", R.string.about_use_map_data, "https://www.openstreetmap.org/copyright"),
    LicenseNotice("ČÚZK", "Ortofoto © ČÚZK – on-line", "CC BY 4.0", R.string.about_use_cz_imagery, "https://www.cuzk.gov.cz/Predpisy/Podminky-poskytovani-prostor-dat-a-sitovych-sluzeb.aspx"),
    LicenseNotice("ČÚZK DMR 5G", "LIDAR terrain © ČÚZK", "CC BY 4.0", R.string.about_use_cz_lidar, "https://cuzk.gov.cz/Uvod/Produkty-a-sluzby/Otevrena-data/Otevrena-data-zakladni-informace.aspx"),
    LicenseNotice("GKÚ Bratislava / ÚGKK SR", "Ortofotomozaika © GKÚ Bratislava, ÚGKK SR", "CC BY 4.0", R.string.about_use_sk_imagery, "https://www.skgeodesy.sk/geoportal-en/zbgis/orthophotomosaic"),
    LicenseNotice("Freemap Slovakia / ÚGKK SR DMR 5.0", "LIDAR terrain © ÚGKK SR, 2017-2023 / Freemap Slovakia", "CC BY 4.0", R.string.about_use_sk_lidar, "https://wiki.openstreetmap.org/wiki/WikiProject_Slovakia/Sources#ÚGKK_SR_DMR_5.0"),
    LicenseNotice("GUGiK / Geoportal Poland", "LIDAR terrain © GUGiK / Geoportal.gov.pl", null, R.string.about_use_pl_lidar, "https://www.geoportal.gov.pl/en/data/digital-elevation-model-dem/", licenseRes = R.string.about_license_attribution_required),
    LicenseNotice("GeoBasis-DE / BKG", "LIDAR terrain © GeoBasis-DE / BKG, 2021", "CC BY 4.0", R.string.about_use_de_lidar, "https://creativecommons.org/licenses/by/4.0/"),
    LicenseNotice("basemap.at / Geoland", "Data source: basemap.at", "CC BY 4.0", R.string.about_use_at_lidar, "https://basemap.at/"),
    LicenseNotice("Lechner Knowledge Center", "Terrain © Lechner Knowledge Center", "CC BY 4.0", R.string.about_use_hu_lidar, "https://creativecommons.org/licenses/by/4.0/"),
    LicenseNotice("GURS / e-prostor Slovenia", "LIDAR terrain © Geodetska uprava Republike Slovenije, 2026-12-25", "CC BY 4.0", R.string.about_use_si_lidar, "https://www.e-prostor.gov.si/dostopi/javni-dostop/"),
    LicenseNotice("Terrain Tiles (AWS Open Data)", "Mapzen; EU-DEM © Copernicus, SRTM © USGS", null, R.string.about_use_relief, "https://github.com/tilezen/joerd/blob/master/docs/attribution.md", licenseRes = R.string.about_license_attribution_required),
    LicenseNotice("Android Jetpack & Compose", "© The Android Open Source Project", "Apache 2.0", R.string.about_use_jetpack, "https://developer.android.com/jetpack"),
    LicenseNotice("Kotlin & kotlinx", "© JetBrains s.r.o.", "Apache 2.0", R.string.about_use_kotlin, "https://kotlinlang.org"),
    LicenseNotice("OkHttp", "© Square, Inc.", "Apache 2.0", R.string.about_use_okhttp, "https://github.com/square/okhttp"),
    LicenseNotice("Material Symbols", "© Google", "Apache 2.0", R.string.about_use_icons, "https://fonts.google.com/icons"),
)

@Composable
fun AboutScreen(state: AboutUiState, actions: AboutActions, modifier: Modifier = Modifier) {
    SettingsScaffold(title = stringResource(R.string.about_title), onBack = actions::onBack, modifier = modifier) {
        block("hero", topPadding = false) {
            val cs = MaterialTheme.colorScheme
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.primaryContainer, contentColor = cs.onPrimaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = MaterialShapes.Cookie12Sided.toShape(), color = cs.primary, contentColor = cs.onPrimary, modifier = Modifier.size(64.dp)) {
                        Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Sensors, null, Modifier.size(32.dp)) }
                    }
                    Spacer(Modifier.size(16.dp))
                    Column {
                        Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineSmall)
                        Text(
                            stringResource(R.string.about_version, state.versionName.ifBlank { "?" }, state.versionCode) +
                                (if (state.buildType.isNotBlank()) " · " + state.buildType else ""),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        state.gitSha?.let { Text(it.take(10), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
        block("tagline") {
            Text(
                stringResource(R.string.about_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        group("safety") {
            row {
                NavRow(
                    it, stringResource(R.string.safety_title), onClick = actions::onOpenSafety,
                    summary = stringResource(R.string.about_safety_summary), leading = { RowIcon(Icons.Outlined.HealthAndSafety) },
                )
            }
        }
        group("licenses", header = { stringResource(R.string.about_licenses_header) }, footer = { stringResource(R.string.about_licenses_footer) }) {
            OpenSourceNotices.forEach { n ->
                row {
                    NavRow(
                        it, n.name, onClick = { actions.onOpenUrl(n.url) },
                        summary = stringResource(n.usage) + "\n" + n.holder + " · " + (n.license ?: stringResource(n.licenseRes)),
                        trailing = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = stringResource(R.string.about_open_link)) },
                        showChevron = false,
                    )
                }
            }
        }
        block("affiliation") {
            Text(
                stringResource(R.string.about_affiliation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}
