package app.fieldtick.importer

import app.fieldtick.importer.handlers.AppSettingsImportHandler
import app.fieldtick.importer.handlers.BackupZipImportHandler
import app.fieldtick.importer.handlers.DetectorConfigImportHandler
import app.fieldtick.importer.handlers.DetectorSettingsImportHandler
import app.fieldtick.importer.handlers.GpxImportHandler
import app.fieldtick.importer.handlers.ImageImportHandler
import app.fieldtick.importer.handlers.SpectrumImportHandler
import app.fieldtick.importer.handlers.TrackImportHandler

/** Factory for the default FieldTick [ImportRegistry] containing all built-in handlers. */
fun createDefaultImportRegistry(
    backend: ImportBackend,
    detectorConfigRegistry: DetectorConfigRegistry = DetectorConfigRegistry(),
): ImportRegistry = ImportRegistry(
    listOf(
        BackupZipImportHandler(backend),
        DetectorSettingsImportHandler(backend),
        AppSettingsImportHandler(backend),
        DetectorConfigImportHandler(detectorConfigRegistry),
        TrackImportHandler(backend),
        GpxImportHandler(backend),
        SpectrumImportHandler(backend),
        ImageImportHandler(backend),
    ),
)
