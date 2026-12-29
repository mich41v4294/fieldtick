package app.fieldtick.detector.linegeiger

import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.DetectorConfigStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test

class LineGeigerConfigRepositoryTest {

    private class MemoryStore : DetectorConfigStore {
        val state = MutableStateFlow<Map<String, CustomDetectorConfig>>(emptyMap())
        override fun observeAll(): Flow<List<CustomDetectorConfig>> = kotlinx.coroutines.flow.flow {
            state.collect { emit(it.values.toList()) }
        }
        override suspend fun list() = state.value.values.toList()
        override suspend fun get(id: String) = state.value[id]
        override suspend fun save(config: CustomDetectorConfig) { state.value = state.value + (config.id to config) }
        override suspend fun delete(id: String) { state.value = state.value - id }
    }

    private val store = MemoryStore()
    private val repo = LineGeigerConfigRepository(store)

    @Test
    fun savesListsDeletesAndExports() = runBlocking {
        val entry = SavedLineGeigerConfig("a", "Bench", LineGeigerConfig(preset = LineGeigerPreset.CURIE_BT), createdAt = 5L)
        repo.save(entry)
        assertThat(repo.list()).containsExactly(entry)
        assertThat(repo.get("a")).isEqualTo(entry)
        assertThat(repo.observeAll().first()).containsExactly(entry)
        assertThat(repo.exportJson("a")).contains(CustomDetectorConfig.SCHEMA)
        assertThat(repo.exportJson("missing")).isNull()
        repo.delete("a")
        assertThat(repo.list()).isEmpty()
        repo.delete("a") // deleting twice is harmless
    }

    @Test
    fun invalidConfigIsNotPersisted() {
        val bad = SavedLineGeigerConfig("b", "Bad", LineGeigerConfig(baudRate = 0))
        val e = assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.save(bad) } }
        assertThat(e.message).contains("Baud rate")
        assertThat(runBlocking { store.list() }).isEmpty()
    }

    @Test
    fun otherDriversAndCorruptEntriesAreSkippedNotFatal() = runBlocking {
        store.save(CustomDetectorConfig("audio", "audio-click", "Audio"))
        store.save(CustomDetectorConfig("corrupt", LineGeigerDriver.ID, "Corrupt", configJson = """{"baudRate":"fast"}"""))
        repo.save(SavedLineGeigerConfig("ok", "Fine", LineGeigerConfig.DEFAULT))
        assertThat(repo.list().map { it.id }).containsExactly("ok")
        assertThat(repo.get("audio")).isNull()
        assertThat(repo.get("corrupt")).isNull()
        Unit
    }

    @Test
    fun importValidatesBeforeSavingAndUsesTheGivenId() = runBlocking {
        val json = LineGeigerConfig(preset = LineGeigerPreset.BARE_CPM).toShareJson("orig", "Shared", createdAt = 9L)
        val imported = repo.importJson(json, "local-1")
        assertThat(imported.id).isEqualTo("local-1")
        assertThat(imported.displayName).isEqualTo("Shared")
        assertThat(repo.get("local-1")).isEqualTo(imported)

        val tooFast = LineGeigerConfig.DEFAULT.copy(baudRate = LineGeigerConfig.MAX_BAUD_RATE + 1).toShareJson("o", "Fast")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.importJson(tooFast, "local-2") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.importJson("{}", "local-3") } }
        assertThat(repo.list().map { it.id }).containsExactly("local-1")
        Unit
    }
}
