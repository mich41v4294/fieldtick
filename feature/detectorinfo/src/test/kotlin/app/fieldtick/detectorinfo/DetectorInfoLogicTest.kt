package app.fieldtick.detectorinfo

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.FirmwareStatus
import app.fieldtick.detector.FirmwareTexts
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detector.RegisterRow
import app.fieldtick.detectorinfo.screenshots.Samples
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DetectorInfoLogicTest {
    private fun row(addr: String, name: String, decoded: String = "1") = RegisterRow(addr, name, "uint32", 4, "0x00000001", decoded, true)

    @Test
    fun firmwareBuildDateFollowsTheLanguage() {
        val sk = localizedBuildStamp("Oct 15 2026 10:18:57", java.util.Locale.forLanguageTag("sk"))
        assertThat(sk).doesNotContain("Oct")
        assertThat(sk).contains("2026")
        assertThat(localizedBuildStamp("Jan  5 2024 12:00:00", java.util.Locale.forLanguageTag("cs"))).doesNotContain("Jan")
        assertThat(localizedBuildStamp("not a date")).isEqualTo("not a date")
    }

    @Test
    fun registerFilterMatchesNameAddressAndValue() {
        val rows = listOf(row("0x8024", "TEMP_degC", "21.50 °C"), row("0xC000", "VBIAS_mV", "26963 mV"), row("0xFFFF000D", "SYS_MCU_TEMP", "29.71 °C"))
        assertThat(RegisterFilter.filter(rows, "").size).isEqualTo(3)
        assertThat(RegisterFilter.filter(rows, "temp").map { it.name }).containsExactly("TEMP_degC", "SYS_MCU_TEMP")
        assertThat(RegisterFilter.filter(rows, "c000").single().name).isEqualTo("VBIAS_mV")
        assertThat(RegisterFilter.filter(rows, "0xffff").single().name).isEqualTo("SYS_MCU_TEMP")
        assertThat(RegisterFilter.filter(rows, "26963").single().name).isEqualTo("VBIAS_mV")
        assertThat(RegisterFilter.filter(rows, "nothing")).isEmpty()
    }

    @Test
    fun verdictNeverClaimsMoreThanItKnows() {
        assertThat((null as FirmwareStatus?).verdict()).isEqualTo(FirmwareVerdict.UNKNOWN)
        assertThat(FirmwareStatus("4.15", "4.15", false).verdict()).isEqualTo(FirmwareVerdict.LATEST_KNOWN)
        assertThat(FirmwareStatus("4.14", "4.15", true).verdict()).isEqualTo(FirmwareVerdict.NEWER_MAY_BE_AVAILABLE)
        assertThat(FirmwareStatus("4.13", "4.15", true, listOf(FirmwareTexts.ADVISORY_DOSE_FIX)).verdict()).isEqualTo(FirmwareVerdict.UPDATE_RECOMMENDED)
        assertThat(FirmwareStatus("4.7", "4.15", true, unsupported = true).verdict()).isEqualTo(FirmwareVerdict.UNSUPPORTED)
        assertThat(FirmwareStatus("1.0", null, false).verdict()).isEqualTo(FirmwareVerdict.UNKNOWN)
    }

    @Test
    fun exportLeavesSerialsOutByDefault() {
        val d = Samples.rc110
        val text = DetectorInfoExport.toText(d, includeSerials = false)
        assertThat(text).doesNotContain("RC-110-012345")
        assertThat(text).contains("[FIRMWARE]")
        assertThat(text).contains("VBIAS_mV")
        assertThat(text).contains("[CONFIGURATION]")
        assertThat(DetectorInfoExport.toText(d, includeSerials = true)).contains("RC-110-012345")
        assertThat(DetectorInfoExport.toText(d, false) { k, f -> if (k == "model") "Modell" else f }).contains("Modell: RC-110")
    }

    @Test
    fun launcherFallsBackToStoreThenWeb() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val path = FirmwareUpdatePath.VendorApp("com.almacode.radiacode", listOf("https://radiacode.com/downloads"), true, emptyList())
        assertThat(OfficialAppLauncher.isInstalled(ctx, path.androidPackage)).isFalse()
        val c = OfficialAppLauncher.candidates(ctx, path)
        assertThat(c.map { it.dataString }).containsExactly("market://details?id=com.almacode.radiacode", "https://radiacode.com/downloads").inOrder()
        assertThat(c.all { it.action == Intent.ACTION_VIEW && it.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0 }).isTrue()
    }
}
