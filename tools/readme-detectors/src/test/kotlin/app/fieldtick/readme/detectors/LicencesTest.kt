package app.fieldtick.readme.detectors

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class LicencesTest {
    private fun art(group: String, id: String, licence: String = "Apache-2.0", version: String = "1.0", name: String? = null) =
        LicenseeArtifact(group, id, version, name, spdxLicenses = listOf(LicenseeLicense(identifier = licence)))

    private val sdk = LicenseeArtifact(
        "com.google.android.gms", "play-services-base", "18.5.0",
        unknownLicenses = listOf(LicenseeLicense(name = "Android Software Development Kit License", url = "https://developer.android.com/studio/terms.html")),
    )
    private val usb = LicenseeArtifact(
        "com.github.mik3y", "usb-serial-for-android", "3.12.0", "usb-serial-for-android",
        spdxLicenses = listOf(LicenseeLicense(identifier = "MIT")),
        scm = LicenseeScm("git://github.com/mik3y/usb-serial-for-android.git"),
    )

    @Test fun `parses a licensee report`() {
        val json = """[{"groupId":"a","artifactId":"b","version":"1","name":"B","spdxLicenses":[{"identifier":"MIT","name":"MIT License","url":"u"}],"scm":{"url":"https://x"},"extra":1}]"""
        val a = parseLicenseeArtifacts(json).single()
        assertThat(a.key).isEqualTo("a:b")
        assertThat(licenceLabel(a)).isEqualTo("MIT")
    }

    @Test fun `families are grouped, mixed licences split, singles named and sorted`() {
        val entries = groupEntries(
            listOf(
                art("androidx.core", "core"), art("androidx.room", "room"), art("androidx.datastore", "ext", "BSD-3-Clause"),
                art("io.netty", "netty-buffer"), art("io.netty", "netty-common"),
                art("com.google.code.gson", "gson", name = "Gson"), sdk, usb,
            ),
        )
        assertThat(entries.map { it.name }).containsExactly(
            "AndroidX libraries (Apache-2.0)", "AndroidX libraries (BSD-3-Clause)", "Google Play services", "Gson", "Netty", "usb-serial-for-android",
        ).inOrder()
        assertThat(entries.single { it.name == "Netty" }.artifacts).hasSize(2)
        assertThat(entries.single { it.name == "Google Play services" }.licence).isEqualTo("Android SDK License")
    }

    @Test fun `scm url is normalised`() {
        val e = groupEntries(listOf(usb)).single()
        assertThat(e.licence).isEqualTo("MIT")
        assertThat(e.url).isEqualTo("https://github.com/mik3y/usb-serial-for-android")
        assertThat(renderLibrariesTsv(listOf(e))).isEqualTo(
            "usb-serial-for-android\tMIT\thttps://github.com/mik3y/usb-serial-for-android\t1\tcom.github.mik3y:usb-serial-for-android:3.12.0\n",
        )
    }

    @Test fun `output is deterministic regardless of input order`() {
        val list = listOf(art("b", "b", name = "B"), art("a", "a", name = "A"), art("androidx.x", "x"), art("androidx.y", "y"))
        assertThat(renderLibrariesTsv(groupEntries(list))).isEqualTo(renderLibrariesTsv(groupEntries(list.reversed())))
    }

    private fun inventory(vararg perConfig: Pair<LicenceConfig, List<LicenseeArtifact>>): LicenceInventory =
        LicenceInventory(perConfig.toMap().mapValues { (_, v) -> mapOf("app" to v, "wear" to emptyList(), FACE_MODULE to emptyList()) })

    @Test fun `build specific libraries are classified by configuration`() {
        val core = art("c", "core")
        val appAuth = art("net.openid", "appauth")
        val all = mapOf(
            LicenceConfig.SIDELOAD to listOf(core, usb),
            LicenceConfig.PLAY to listOf(core),
            LicenceConfig.SIDELOAD_DRIVE to listOf(core, usb, appAuth),
            LicenceConfig.PLAY_DRIVE to listOf(core, appAuth),
        )
        val inv = inventory(*all.map { it.key to it.value }.toTypedArray())
        assertThat(inv.common().map { it.key }).containsExactly("c:core")
        assertThat(inv.sideloadOnly().map { it.key }).containsExactly(usb.key)
        assertThat(inv.driveOnly().map { it.key }).containsExactly("net.openid:appauth")
    }

    @Test fun `an unsupported presence pattern fails loudly`() {
        val odd = art("o", "odd")
        val inv = inventory(
            LicenceConfig.SIDELOAD to listOf(odd), LicenceConfig.PLAY to emptyList(),
            LicenceConfig.SIDELOAD_DRIVE to emptyList(), LicenceConfig.PLAY_DRIVE to emptyList(),
        )
        assertThrows(IllegalStateException::class.java) { inv.sideloadOnly() }
    }
}
