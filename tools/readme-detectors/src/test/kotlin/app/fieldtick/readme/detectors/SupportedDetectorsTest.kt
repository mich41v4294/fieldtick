package app.fieldtick.readme.detectors

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SupportedDetectorsTest {
    @Test
    fun discoversMetadataRecursivelyAndRendersInStableOrder() {
        val detectors = discoverDetectors(fixtureRoot())

        assertThat(detectors.map { it.metadata.displayName })
            .containsExactly("Alpha", "Audio input", "Zeta").inOrder()
        assertThat(detectors.map { it.source }).contains(
            "core/audiopulse-android/src/main/kotlin/example/audio/audio-input-driver-metadata.json",
        )

        val original = File(fixtureRoot(), "README.md").readText()
        val rendered = renderReadme(original, detectors)
        assertThat(rendered).contains("## Supported detectors")
        assertThat(rendered).contains("### Alpha")
        assertThat(rendered).contains("No dedicated guide; this fixture intentionally omits a link.")
        assertThat(rendered).contains("### [Zeta](docs/drivers/ZETA.md)")
        assertThat(rendered).contains("Experimental; read-only")
        assertThat(rendered).contains("Experimental (simulator)")
        assertThat(rendered).contains("Tail remains unchanged.")
        assertThat(renderReadme(rendered, detectors)).isEqualTo(rendered)
    }

    @Test
    fun generationIsIdempotentAndCheckModeRejectsStaleReadme() = withTempFixture { repo ->
        val stale = assertThrows(StaleReadmeException::class.java) { generate(repo, check = true) }
        assertThat(stale).hasMessageThat().contains("generateDocs")

        val first = generate(repo, check = false)
        assertThat(first.changed).isTrue()
        assertThat(first.detectorCount).isEqualTo(3)
        assertThat(generate(repo, check = true).changed).isFalse()
        assertThat(generate(repo, check = false).changed).isFalse()
    }

    @Test
    fun sharedTransportAndGuideAreRenderedOnce() {
        fun detector(name: String) = DiscoveredDetector(
            DetectorMetadata(
                displayName = name,
                transports = listOf("USB serial (USB OTG)"),
                status = "experimental",
                capabilities = listOf("Live count rate"),
                limitations = "Test limitation",
                attribution = "Test attribution",
                documentation = "docs/drivers/USB_TRANSPORTS.md",
            ),
            "$name metadata",
        )
        val original = File(fixtureRoot(), "README.md").readText()
        val rendered = renderReadme(original, listOf(detector("Alpha"), detector("Beta")))
        assertThat(rendered).contains("### [USB serial (USB OTG)](docs/drivers/USB_TRANSPORTS.md)")
        assertThat(rendered).contains("#### Alpha")
        assertThat(rendered).contains("#### Beta")
        assertThat(rendered).doesNotContain("- **Transport:** USB serial (USB OTG)")
        assertThat(rendered.split("docs/drivers/USB_TRANSPORTS.md").size - 1).isEqualTo(1)
    }

    @Test
    fun differentGuidesKeepOriginalDetectorOrder() {
        fun detector(name: String) = DiscoveredDetector(
            DetectorMetadata(
                displayName = name,
                transports = listOf("Bluetooth LE (BLE GATT)"),
                status = "experimental",
                capabilities = listOf("Live count rate"),
                limitations = "Test limitation",
                attribution = "Test attribution",
                documentation = "docs/drivers/$name.md",
            ),
            "$name metadata",
        )
        val original = File(fixtureRoot(), "README.md").readText()
        val rendered = renderReadme(original, listOf(detector("Alpha"), detector("Beta"), detector("Gamma")))

        val alpha = rendered.indexOf("### [Alpha](docs/drivers/Alpha.md)")
        val beta = rendered.indexOf("### [Beta](docs/drivers/Beta.md)")
        val gamma = rendered.indexOf("### [Gamma](docs/drivers/Gamma.md)")
        assertThat(alpha).isGreaterThan(-1)
        assertThat(beta).isGreaterThan(alpha)
        assertThat(gamma).isGreaterThan(beta)
    }

    @Test
    fun invalidMetadataFailsWithItsPath() = withTempFixture { repo ->
        val invalid = File(repo, "core/detector-bad/src/main/kotlin/bad/bad-driver-metadata.json")
        invalid.parentFile.mkdirs()
        invalid.writeText(
            """
            {
              "displayName": "Bad",
              "transports": ["Test"],
              "status": "unknown",
              "capabilities": ["Test"],
              "limitations": "Test",
              "attribution": "Test"
            }
            """.trimIndent(),
        )

        val error = assertThrows(IllegalArgumentException::class.java) { generate(repo, check = false) }
        assertThat(error).hasMessageThat().contains("bad-driver-metadata.json")
        assertThat(error).hasMessageThat().contains("status")
    }

    @Test
    fun missingDocumentationAndNoteFailsWithItsPath() = withTempFixture { repo ->
        val missing = File(repo, "core/detector-missing/src/main/kotlin/missing/missing-driver-metadata.json")
        missing.parentFile.mkdirs()
        missing.writeText(
            """
            {
              "displayName": "Missing docs",
              "transports": ["Test"],
              "status": "experimental",
              "capabilities": ["Test"],
              "limitations": "Test",
              "attribution": "Test"
            }
            """.trimIndent(),
        )

        val error = assertThrows(IllegalArgumentException::class.java) { generate(repo, check = false) }
        assertThat(error).hasMessageThat().contains("missing-driver-metadata.json")
        assertThat(error).hasMessageThat().contains("documentationNote")
    }

    @Test
    fun missingOrDuplicateMarkersAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { renderReadme("# No markers", emptyList()) }
        val begin = Markers.begin(DETECTORS_ID)
        val duplicate = "$begin\n$begin\n${Markers.end(DETECTORS_ID)}"
        assertThrows(IllegalArgumentException::class.java) { renderReadme(duplicate, emptyList()) }
    }

    private fun fixtureRoot(): File {
        val resource = requireNotNull(javaClass.getResource("/fixtures/supported-detectors/README.md"))
        return File(resource.toURI()).parentFile
    }

    private fun withTempFixture(block: (File) -> Unit) {
        val temp = Files.createTempDirectory("supported-detectors-test").toFile()
        try {
            val repo = File(temp, "repo")
            fixtureRoot().copyRecursively(repo, overwrite = true)
            block(repo)
        } finally {
            temp.deleteRecursively()
        }
    }
}
