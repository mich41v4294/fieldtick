package app.fieldtick

import app.fieldtick.detector.DriverRegistry

/**
 * The drivers a user can pick, given the two independent switches:
 * - [experimentalDetectors]: drivers whose [app.fieldtick.detector.DetectorDriver.experimental] flag is set
 *   (labelled "Experimental" in every picker). On by default.
 * - [developerMode]: built-in simulators that are flagged experimental (e.g. the ScintiCore simulator). Turning
 *   experimental detectors on never exposes a simulator; turning developer mode on does not force experimental
 *   hardware drivers on either.
 *
 * Stable drivers (including the stable RC-110 simulator) are always visible.
 */
fun DriverRegistry.visibleTo(experimentalDetectors: Boolean, developerMode: Boolean): DriverRegistry =
    DriverRegistry(
        drivers.filter { d ->
            when {
                !d.experimental -> true
                d.isSimulator -> developerMode
                else -> experimentalDetectors
            }
        }
    )
