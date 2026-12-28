package app.fieldtick.importer

import app.fieldtick.importer.handlers.AppSettingsImportHandler
import app.fieldtick.importer.handlers.BackupZipImportHandler
import app.fieldtick.importer.handlers.BgeigieImportHandler
import app.fieldtick.importer.handlers.DetectorConfigImportHandler
import app.fieldtick.importer.handlers.DetectorSettingsImportHandler
import app.fieldtick.importer.handlers.GpxImportHandler
import app.fieldtick.importer.handlers.ImageImportHandler
import app.fieldtick.importer.handlers.RcspgImportHandler
import app.fieldtick.importer.handlers.SpectrumImportHandler
import app.fieldtick.importer.handlers.TripImportHandler
import app.fieldtick.importer.handlers.TrackImportHandler

/** Factory for the default FieldTick [ImportRegistry] containing all built-in handlers. */
fun createDefaultImportRegistry(
    backend: ImportBackend,
    strings: ImportStrings,
    detectorConfigRegistry: DetectorConfigRegistry = DetectorConfigRegistry(),
): ImportRegistry = ImportRegistry(
    strings = strings,
    initialHandlers = listOf(
        BackupZipImportHandler(backend, strings),
        TripImportHandler(backend, strings),
        DetectorSettingsImportHandler(backend, strings),
        AppSettingsImportHandler(backend, strings),
        DetectorConfigImportHandler(detectorConfigRegistry, strings),
        TrackImportHandler(backend, strings),
        BgeigieImportHandler(backend, strings),
        GpxImportHandler(backend, strings),
        SpectrumImportHandler(backend, strings),
        RcspgImportHandler(backend, strings),
        ImageImportHandler(backend, strings),
    ),
)
