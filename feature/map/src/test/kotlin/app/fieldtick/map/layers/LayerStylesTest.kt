package app.fieldtick.map.layers

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LayerStylesTest {
    private fun sel(bg: LayerId, vararg on: LayerId) = LayerSelection(bg, on.toSet())
    private val prospecting = LayerStyles.builtIn.first { it.id == LayerStyles.PROSPECTING }

    @Test fun `built in styles only use styled layers and valid backgrounds`() {
        assertThat(LayerStyles.builtIn.map { it.id }).containsExactly("field", "prospecting", "history", "terrain", "radiation").inOrder()
        LayerStyles.builtIn.forEach { s ->
            assertThat(LayerCatalog[s.background].kind).isEqualTo(LayerKind.BACKGROUND)
            s.layers.forEach { assertThat(LayerCatalog[it].styled).isTrue() }
            assertThat(s.builtIn).isTrue()
        }
    }

    @Test fun `curated definitions`() {
        fun s(id: String) = LayerStyles.builtIn.first { it.id == id }
        assertThat(s("history").background).isEqualTo(LayerId.BG_HISTORIC)
        assertThat(s("history").layers).containsExactly(LayerId.TRACK, LayerId.FINDS)
        assertThat(s("terrain").background).isEqualTo(LayerId.BG_SATELLITE)
        assertThat(s("terrain").layers).containsExactly(LayerId.LIDAR, LayerId.RELIEF, LayerId.TERRAIN_3D, LayerId.CONTOURS)
        assertThat(s("field").layers).containsExactly(LayerId.TRACK, LayerId.FINDS, LayerId.SURVEY_HEAT)
        assertThat(s("radiation").background).isEqualTo(LayerId.BG_TOPO)
        assertThat(s("radiation").layers).containsAtLeast(LayerId.ZHAVA, LayerId.SAFECAST, LayerId.BFS)
    }

    @Test fun `no changes when the map matches, changes counted otherwise`() {
        val exact = sel(prospecting.background, *prospecting.layers.toTypedArray())
        assertThat(LayerStyles.changes(exact, prospecting)).isEmpty()
        val changed = LayerSelection(LayerId.BG_SATELLITE, exact.on - LayerId.LIDAR + LayerId.CONTOURS)
        val c = LayerStyles.changes(changed, prospecting)
        assertThat(c).hasSize(3)
        assertThat(c).contains(StyleChange.Layer(LayerId.LIDAR, true))
        assertThat(c).contains(StyleChange.Layer(LayerId.CONTOURS, false))
    }

    @Test fun `layers a style does not own are ignored`() {
        val exact = sel(prospecting.background, *prospecting.layers.toTypedArray(), LayerId.GROUP, LayerId.IMPORTED, LayerId.COVERAGE)
        assertThat(LayerStyles.changes(exact, prospecting)).isEmpty()
    }

    @Test fun `hidden layers are not counted when not relevant`() {
        val cur = sel(LayerId.BG_TOPO, LayerId.TRACK, LayerId.FINDS, LayerId.SURVEY_HEAT, LayerId.CADASTRE)
        val field = LayerStyles.builtIn.first { it.id == "field" }
        assertThat(LayerStyles.changes(cur, field)).hasSize(1)
        assertThat(LayerStyles.changes(cur, field) { it != LayerId.CADASTRE }).isEmpty()
    }

    @Test fun `plan sets every styled layer`() {
        val plan = LayerStyles.plan(prospecting)
        assertThat(plan.background).isEqualTo(LayerId.BG_TOPO)
        assertThat(plan.layers.keys).containsExactlyElementsIn(LayerCatalog.styled.map { it.id })
        assertThat(plan.layers[LayerId.LIDAR]).isTrue()
        assertThat(plan.layers[LayerId.GEOLOGY]).isFalse()
        assertThat(plan.layers[LayerId.RELIEF]).isFalse()
        assertThat(plan.layers[LayerId.CADASTRE]).isFalse()
        assertThat(plan.layers).doesNotContainKey(LayerId.GROUP)
    }

    @Test fun `applying then diffing is empty (reset)`() {
        val plan = LayerStyles.plan(prospecting)
        val after = LayerSelection(plan.background, plan.layers.filterValues { it }.keys)
        assertThat(LayerStyles.changes(after, prospecting)).isEmpty()
    }

    @Test fun `active style is the stored one, else the exact match, else none`() {
        val styles = LayerStyles.builtIn
        val exactField = sel(LayerId.BG_TOPO, LayerId.TRACK, LayerId.FINDS, LayerId.SURVEY_HEAT)
        assertThat(LayerStyles.activeId(exactField, "", styles)).isEqualTo("field")
        assertThat(LayerStyles.activeId(exactField, "prospecting", styles)).isEqualTo("prospecting")
        assertThat(LayerStyles.activeId(exactField, "gone", styles)).isEqualTo("field")
        assertThat(LayerStyles.activeId(sel(LayerId.BG_STANDARD), "", styles)).isNull()
    }

    @Test fun `user styles save rename delete and limit`() {
        val cur = sel(LayerId.BG_SATELLITE, LayerId.LIDAR, LayerId.GROUP, LayerId.TRACK)
        val mine = LayerStyles.capture("u1", "  My   walk  ", cur)
        assertThat(mine.name).isEqualTo("My walk")
        assertThat(mine.layers).containsExactly(LayerId.LIDAR, LayerId.TRACK)
        var list = LayerStyles.save(emptyList(), mine)!!
        list = LayerStyles.rename(list, "u1", "Renamed")
        assertThat(list.single().name).isEqualTo("Renamed")
        list = LayerStyles.update(list, "u1", sel(LayerId.BG_TOPO, LayerId.FINDS))
        assertThat(list.single().background).isEqualTo(LayerId.BG_TOPO)
        assertThat(list.single().layers).containsExactly(LayerId.FINDS)
        assertThat(LayerStyles.newUserId(list)).isEqualTo("u2")
        assertThat(LayerStyles.delete(list, "u1")).isEmpty()
        val full = (1..LayerStyles.MAX_USER_STYLES).map { LayerStyle("u$it", LayerId.BG_TOPO, emptySet(), "n$it") }
        assertThat(LayerStyles.save(full, mine)).isNull()
        assertThat(LayerStyles.cleanName("x".repeat(60))).hasLength(LayerStyles.MAX_NAME_LENGTH)
        assertThat(LayerStyles.cleanName("   ")).isEqualTo("?")
    }

    @Test fun `saving the current map can overwrite an existing user style or create a new one`() {
        val a = LayerStyle("u1", LayerId.BG_TOPO, setOf(LayerId.TRACK), "Walk")
        val b = LayerStyle("u2", LayerId.BG_SATELLITE, setOf(LayerId.LIDAR), "Dig")
        val cur = sel(LayerId.BG_HISTORIC, LayerId.FINDS, LayerId.GROUP)

        val over = LayerStyles.saveCurrent(listOf(a, b), "u2", "ignored name", cur)!!
        assertThat(over.id).isEqualTo("u2")
        assertThat(over.styles.map { it.id }).containsExactly("u1", "u2").inOrder()
        assertThat(over.styles[0]).isEqualTo(a)
        assertThat(over.styles[1].name).isEqualTo("Dig")
        assertThat(over.styles[1].background).isEqualTo(LayerId.BG_HISTORIC)
        assertThat(over.styles[1].layers).containsExactly(LayerId.FINDS)

        val fresh = LayerStyles.saveCurrent(listOf(a, b), null, " New ", cur)!!
        assertThat(fresh.id).isEqualTo("u3")
        assertThat(fresh.styles).hasSize(3)
        assertThat(fresh.styles.last().name).isEqualTo("New")

        // A stale id becomes a new style; overwriting still works when the limit is reached, a new style does not.
        assertThat(LayerStyles.saveCurrent(listOf(a), "gone", "X", cur)!!.id).isEqualTo("u2")
        val full = (1..LayerStyles.MAX_USER_STYLES).map { LayerStyle("u$it", LayerId.BG_TOPO, emptySet(), "n$it") }
        assertThat(LayerStyles.saveCurrent(full, null, "X", cur)).isNull()
        assertThat(LayerStyles.saveCurrent(full, "u3", "X", cur)!!.styles).hasSize(LayerStyles.MAX_USER_STYLES)
    }

    @Test fun `storage round trip keeps unicode and drops bad lines`() {
        val styles = listOf(
            LayerStyle("u1", LayerId.BG_HISTORIC, setOf(LayerId.TRACK, LayerId.CONTOURS), "Šumava | výlet\nx"),
            LayerStyle("u2", LayerId.BG_TOPO, emptySet(), "Empty"),
        )
        val back = LayerStyles.decode(LayerStyles.encode(styles))
        assertThat(back.map { it.name }).containsExactly("Šumava | výlet\nx".take(LayerStyles.MAX_NAME_LENGTH), "Empty").inOrder()
        assertThat(back[0].layers).containsExactly(LayerId.TRACK, LayerId.CONTOURS)
        val junk = "garbage\nfield|A|bg_topo|track\nu9|B|bg_nope|track\nu3|C|bg_topo|track,future_layer,group\n\nu4|%ZZ|bg_topo|"
        val out = LayerStyles.decode(junk)
        assertThat(out.map { it.id }).containsExactly("u3")
        assertThat(out.single().layers).containsExactly(LayerId.TRACK)
        assertThat(LayerStyles.decode("")).isEmpty()
    }
}
