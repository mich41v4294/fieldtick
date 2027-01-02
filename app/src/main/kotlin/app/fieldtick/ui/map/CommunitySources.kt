package app.fieldtick.ui.map

import android.content.Context
import app.fieldtick.bfs.BfsGraph
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.safecast.SafecastGraph
import app.fieldtick.zhava.ZhavaGraph

/**
 * The community data sources of the Map tab. Adding a source = implementing
 * [app.fieldtick.community.data.CommunitySource] in its own module and adding it here; the map
 * layer, filters, near me, search, detail sheet, legend and attribution come with it.
 *
 * Order is draw order: the last source draws on top and gets taps first (Žhavá místa's curated
 * places stay above Safecast's dense drive readings, which stay above the sparse BfS probes). The Layers sheet lists them top first.
 */
object CommunitySources {
    fun all(context: Context): List<CommunitySource> {
        return listOf(
            BfsGraph.repository(context),
            SafecastGraph.repository(context),
            ZhavaGraph.repository(context),
        )
    }
}
