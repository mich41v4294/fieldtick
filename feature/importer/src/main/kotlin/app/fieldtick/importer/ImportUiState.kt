package app.fieldtick.importer

/** Lifecycle state of a single item in the Import Hub queue. */
sealed interface ImportItemStatus {
    data object Inspecting : ImportItemStatus
    data object Ready : ImportItemStatus
    data object Importing : ImportItemStatus
    data class Done(val result: ImportResult.Success) : ImportItemStatus
    data class Failed(
        val reason: String,
        val errorCode: ImportErrorCode? = null,
        val securityViolation: Boolean = false,
    ) : ImportItemStatus
}

/** One item queued inside the Import Hub sheet/screen. */
data class ImportQueueItem(
    val id: String,
    val displayName: String,
    val staged: StagedImportFile? = null,
    val handlerId: String? = null,
    /** Matched format is retained even when previewing fails, so the card is not mislabeled. */
    val kind: ImportKind = ImportKind.UNKNOWN,
    val preview: ImportPreview? = null,
    val options: ImportOptions = ImportOptions(),
    val status: ImportItemStatus = ImportItemStatus.Inspecting,
) {
    val canImport: Boolean
        get() = status is ImportItemStatus.Ready && preview != null &&
            when (val p = preview) {
                is ImportPreview.DetectorConfig -> p.pluginRegistered && p.validation.valid
                is ImportPreview.Track -> p.duplicateSessionId == null || options.allowDuplicateTrack
                is ImportPreview.Gpx -> (p.duplicateLayerId == null || options.allowDuplicateMapLayer) && !p.nothingLeft(options.importMapAreas)
                else -> true
            }
}

/** Full UI state of the Import Hub screen. */
data class ImportHubUiState(
    val items: List<ImportQueueItem> = emptyList(),
    val isInspecting: Boolean = false,
    val isImporting: Boolean = false,
    val progressFraction: Float? = null,
    val finished: Boolean = false,
    /** Files of the share beyond [ImportSizeCaps.MAX_FILES_PER_SHARE], not taken. */
    val skippedOverLimit: Int = 0,
) {
    val readyCount: Int get() = items.count { it.canImport }
    val doneCount: Int get() = items.count { it.status is ImportItemStatus.Done }
    val failedCount: Int get() = items.count { it.status is ImportItemStatus.Failed }

    /** Backups that were only staged: they restore after a confirmation and restart in Backup, so "imported" would be wrong. */
    val stagedBackupCount: Int get() = items.count { (it.status as? ImportItemStatus.Done)?.result?.requiresRestartConfirm == true }

    /** Every finished file was a staged backup (nothing else was imported, nothing failed). */
    val onlyStagedBackups: Boolean get() = finished && failedCount == 0 && stagedBackupCount > 0 && stagedBackupCount == doneCount
    val hasActionableItems: Boolean get() = readyCount > 0 && !isInspecting && !isImporting
}
