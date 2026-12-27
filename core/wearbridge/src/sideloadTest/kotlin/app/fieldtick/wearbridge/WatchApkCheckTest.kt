package app.fieldtick.wearbridge

import app.fieldtick.wearbridge.WatchApkCheck.Verdict
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchApkCheckTest {
    private val own = setOf("aa11")

    @Test fun acceptsTheSamePackageSignedWithTheSameKey() {
        assertThat(WatchApkCheck.verdict("app.fieldtick", "app.fieldtick", own, own)).isEqualTo(Verdict.OK)
    }

    @Test fun rejectsUnparsableOtherPackagesUnsignedAndForeignKeys() {
        assertThat(WatchApkCheck.verdict("app.fieldtick", null, own, own)).isEqualTo(Verdict.UNREADABLE)
        assertThat(WatchApkCheck.verdict("app.fieldtick", "com.other", own, own)).isEqualTo(Verdict.WRONG_PACKAGE)
        assertThat(WatchApkCheck.verdict("app.fieldtick", "app.fieldtick", own, emptySet())).isEqualTo(Verdict.NOT_SIGNED)
        assertThat(WatchApkCheck.verdict("app.fieldtick", "app.fieldtick", own, setOf("bb22"))).isEqualTo(Verdict.DIFFERENT_KEY)
        // A rotated/extra signer set is not "the same key".
        assertThat(WatchApkCheck.verdict("app.fieldtick", "app.fieldtick", own, setOf("aa11", "bb22"))).isEqualTo(Verdict.DIFFERENT_KEY)
    }

    @Test fun anUnknownOwnKeyDoesNotBlockTheInstall() {
        // If the phone's own certificates could not be read, the watch's installer is the judge.
        assertThat(WatchApkCheck.verdict("app.fieldtick", "app.fieldtick", emptySet(), setOf("bb22"))).isEqualTo(Verdict.OK)
    }
}
