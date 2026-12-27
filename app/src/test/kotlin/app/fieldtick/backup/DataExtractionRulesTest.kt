package app.fieldtick.backup

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Cloud backup and device-to-device transfer carry nothing of the app (GROUP_MODE.md "Data on device and backups"):
 * `allowBackup="false"` alone does not stop an Android 12+ device transfer, which would copy the database with friends' group
 * data (in plain text) to a phone that has neither the keys nor the identity. Checked on the source files.
 */
class DataExtractionRulesTest {
    private val res = File("src/main/res/xml")
    private val domains = listOf("root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref")

    private fun parse(f: File): Element = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).documentElement

    private fun excludes(e: Element): Set<String> {
        val out = HashSet<String>()
        val nodes = e.getElementsByTagName("exclude")
        for (i in 0 until nodes.length) {
            val x = nodes.item(i) as Element
            if (x.parentNode == e) out += x.getAttribute("domain") + ":" + x.getAttribute("path")
        }
        return out
    }

    private fun includes(e: Element) = e.getElementsByTagName("include").length

    @Test fun theManifestTurnsBackupOffAndPointsAtBothRuleFiles() {
        val app = parse(File("src/main/AndroidManifest.xml")).getElementsByTagName("application").item(0) as Element
        assertThat(app.getAttribute("android:allowBackup")).isEqualTo("false")
        assertThat(app.getAttribute("android:dataExtractionRules")).isEqualTo("@xml/data_extraction_rules")
        assertThat(app.getAttribute("android:fullBackupContent")).isEqualTo("@xml/backup_rules")
    }

    @Test fun cloudBackupAndDeviceTransferExcludeEveryDomain() {
        val rules = parse(File(res, "data_extraction_rules.xml"))
        assertThat(rules.tagName).isEqualTo("data-extraction-rules")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val e = rules.getElementsByTagName(section).item(0) as Element
            // an <include> would turn the rules into an allow list of what it names
            assertThat(includes(e)).isEqualTo(0)
            assertThat(excludes(e)).containsAtLeastElementsIn(domains.map { "$it:." })
        }
    }

    @Test fun olderAndroidVersionsExcludeEveryDomainToo() {
        val rules = parse(File(res, "backup_rules.xml"))
        assertThat(rules.tagName).isEqualTo("full-backup-content")
        assertThat(includes(rules)).isEqualTo(0)
        assertThat(excludes(rules)).containsAtLeastElementsIn(domains.map { "$it:." })
    }
}
