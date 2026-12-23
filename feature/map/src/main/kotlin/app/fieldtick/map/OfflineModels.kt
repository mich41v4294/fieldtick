package app.fieldtick.map

enum class RegionState {
    /** Downloading now. */
    DOWNLOADING,

    /** Stopped by the user (or not resumed yet after a restart); can be resumed. */
    PAUSED,

    /** All resources stored; usable offline. */
    COMPLETE,

    /** Stopped because the provider's per-download limit was reached; delete and pick a smaller area. */
    LIMIT_REACHED,
}

/** UI model of one downloaded / downloading offline area. */
data class OfflineRegionUi(
    val id: Long,
    val name: String,
    /** Null for regions created by something else (foreign metadata). */
    val baseMap: BaseMap?,
    val bounds: GeoBounds?,
    val minZoom: Int,
    val maxZoom: Int,
    val createdWallMs: Long,
    val state: RegionState,
    val completedBytes: Long,
    val completedResources: Long,
    val requiredResources: Long,
    /** False while MapLibre is still discovering resources (progress may jump back). */
    val requiredPrecise: Boolean,
    val estimatedBytes: Long,
    /** Last transient error (e.g. no connection); MapLibre retries automatically. */
    val lastError: String? = null,
) {
    /** 0..1, or null if unknown yet. */
    val progress: Float?
        get() = when {
            state == RegionState.COMPLETE -> 1f
            requiredResources <= 0 -> null
            else -> (completedResources.toFloat() / requiredResources).coerceIn(0f, 1f)
        }
}

/** Everything [OfflineRegionsScreen] needs. */
data class OfflineRegionsUiState(
    val regions: List<OfflineRegionUi> = emptyList(),
    /** Size of MapLibre's database file (regions + ambient cache), if known. */
    val databaseBytes: Long? = null,
    /** Estimate for downloading the currently visible area with the current base map, if any. */
    val visibleAreaEstimate: OfflineEstimate? = null,
    val busy: Boolean = false,
    val message: String? = null,
) {
    val regionBytes: Long get() = regions.sumOf { it.completedBytes }
}
