package app.fieldtick.ui.nav

/** The list-detail pairs of the app: each family is one `ListDetailPaneScaffold` scene (see `AppNavDisplay`). */
enum class PaneFamily { RECORDS, SETTINGS, GROUP }

enum class PaneRole { LIST, DETAIL }

/** A route's place in a list-detail pair. */
data class PaneSpec(val family: PaneFamily, val role: PaneRole)

/**
 * Which routes are the list or the detail of a pair. In a wide window (two panes) a list route is shown with the
 * detail beside it (or a placeholder); in a narrow window they are ordinary full-screen pages on the stack, as before.
 *
 * - Records: the Records destination (Sessions / Rocks / Finds) is the list; a session or find is its detail.
 * - Settings: the Settings root is the list; every settings page opened from it is a detail.
 * - Group: Group home is the list; a group, creating, joining, its settings and invites are details.
 */
val Route.pane: PaneSpec?
    get() = when (this) {
        Route.Records -> PaneSpec(PaneFamily.RECORDS, PaneRole.LIST)
        is Route.SessionDetail, is Route.FindDetail -> PaneSpec(PaneFamily.RECORDS, PaneRole.DETAIL)

        Route.Settings -> PaneSpec(PaneFamily.SETTINGS, PaneRole.LIST)
        is Route.SettingsSection, Route.Device, Route.Integrations, Route.Printers, Route.Notifications, Route.AudioInputSetup,
        Route.DetectorDetails, Route.CheckSource, Route.Diagnostics, Route.Permissions, Route.About,
        Route.Safety, Route.Debug, Route.DetectorRequest, Route.OfflineMaps,
        -> PaneSpec(PaneFamily.SETTINGS, PaneRole.DETAIL)

        Route.GroupHome -> PaneSpec(PaneFamily.GROUP, PaneRole.LIST)
        is Route.GroupDetail, Route.GroupCreate, Route.GroupJoin, Route.GroupSettings, is Route.GroupInvite, is Route.GroupLeaderboard ->
            PaneSpec(PaneFamily.GROUP, PaneRole.DETAIL)

        else -> null
    }
