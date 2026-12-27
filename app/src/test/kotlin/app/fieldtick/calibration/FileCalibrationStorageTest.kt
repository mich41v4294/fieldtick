package app.fieldtick.calibration

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileCalibrationStorageTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `writes replace the file and leave no temp file`() {
        val f = File(tmp.root, "energy-calibration.json")
        val s = FileCalibrationStorage(f)
        assertThat(s.read()).isNull()
        s.write("{\"a\":1}")
        s.write("{\"a\":2}")
        assertThat(s.read()).isEqualTo("{\"a\":2}")
        assertThat(File(tmp.root, "energy-calibration.json.tmp").exists()).isFalse()
    }

    @Test fun `a replace interrupted after the old file was deleted is recovered from the temp file`() {
        val f = File(tmp.root, "energy-calibration.json")
        File(tmp.root, "energy-calibration.json.tmp").writeText("{\"a\":3}")
        assertThat(FileCalibrationStorage(f).read()).isEqualTo("{\"a\":3}")
    }

    @Test fun `an unreadable file is set aside instead of being overwritten`() {
        val f = File(tmp.root, "energy-calibration.json").apply { writeText("garbage") }
        FileCalibrationStorage(f).setAside()
        assertThat(f.exists()).isFalse()
        assertThat(File(tmp.root, "energy-calibration.json.unreadable").readText()).isEqualTo("garbage")
    }
}
