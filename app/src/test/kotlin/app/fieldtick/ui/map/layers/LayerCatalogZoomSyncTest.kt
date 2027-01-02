package app.fieldtick.ui.map.layers

import app.fieldtick.bfs.data.BfsRepository
import app.fieldtick.map.layers.LayerCatalog
import app.fieldtick.map.layers.LayerId
import app.fieldtick.safecast.data.SafecastRepository
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** `:feature:map` cannot see the source modules, so the catalogue mirrors their first zoom levels; this keeps the copies honest. */
class LayerCatalogZoomSyncTest {
    @Test fun `the catalogue zoom windows of the community sources are the repositories' minimum zooms`() {
        assertThat(LayerCatalog[LayerId.SAFECAST].zoom.min.toDouble()).isEqualTo(SafecastRepository.MIN_ZOOM)
        assertThat(LayerCatalog[LayerId.BFS].zoom.min.toDouble()).isEqualTo(BfsRepository.MIN_ZOOM)
    }
}
