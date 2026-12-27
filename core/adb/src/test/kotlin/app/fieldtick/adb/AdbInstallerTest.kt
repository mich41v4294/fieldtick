package app.fieldtick.adb

import com.google.common.truth.Truth.assertThat
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import org.junit.Test

/** End-to-end installs against [FakeAdbd]: success, every failure class, cancellation. */
class AdbInstallerTest {
    private val keyRing = AdbKeyRing.generate()

    private fun apk(size: Int = 20_000): ByteArray = ByteArray(size) { (it * 31).toByte() }.also {
        it[0] = 'P'.code.toByte(); it[1] = 'K'.code.toByte(); it[2] = 3; it[3] = 4
    }

    private fun install(
        server: FakeAdbd,
        apk: ByteArray = apk(),
        ioMs: Int = 5_000,
        connectMs: Int = 5_000,
        resultMs: Int = 10_000,
        cancel: AdbInstaller.CancelToken = AdbInstaller.CancelToken(),
        progress: (Int, Int) -> Unit = { _, _ -> },
    ) = AdbInstaller.installApk("127.0.0.1", server.port, keyRing, apk, progress, connectMs, ioMs, resultMs, cancel)

    @Test fun plainInstallSucceedsAndStreamsExactBytes() {
        val apk = apk()
        FakeAdbd(features = "shell_v2,cmd").use { server ->
            val progress = mutableListOf<Int>()
            val outcome = install(server, apk) { sent, total ->
                assertThat(total).isEqualTo(apk.size)
                progress += sent
            }
            assertThat(outcome).isInstanceOf(AdbInstaller.InstallOutcome.Success::class.java)
            assertThat(server.destinations).containsExactly("exec:cmd package install -r -t -g -S ${apk.size}")
            assertThat(server.received).isEqualTo(apk)
            assertThat(progress).isNotEmpty()
            assertThat(progress.last()).isEqualTo(apk.size)
            assertThat(progress).isInOrder()
        }
    }

    @Test fun abbExecIsPreferredWhenAdvertised() {
        FakeAdbd(features = "shell_v2,cmd,abb_exec").use { server ->
            val outcome = install(server)
            assertThat(outcome).isInstanceOf(AdbInstaller.InstallOutcome.Success::class.java)
            assertThat(server.destinations.single()).startsWith("abb_exec:package\u0000install\u0000")
        }
    }

    @Test fun resultArrivingAfterALongIdleGapIsStillRead() {
        // `pm` verifies/dexopts for a while after the last byte; the idle link must not time out.
        FakeAdbd(reportDelayMs = 1_500).use { server ->
            val outcome = install(server, ioMs = 600, resultMs = 8_000)
            assertThat(outcome).isInstanceOf(AdbInstaller.InstallOutcome.Success::class.java)
        }
    }

    @Test fun tlsInstallPresentsTheKeyRingCertificate() {
        FakeAdbd(tls = true).use { server ->
            val outcome = install(server)
            assertThat(outcome).isInstanceOf(AdbInstaller.InstallOutcome.Success::class.java)
            assertThat(server.clientPublicModulus).isEqualTo(keyRing.publicKey.modulus)
        }
    }

    @Test fun tlsInstallWithAnUnauthorizedKeyReportsNotPaired() {
        FakeAdbd(tls = true, rejectClient = true).use { server ->
            val outcome = install(server)
            assertThat(outcome).isInstanceOf(AdbInstaller.InstallOutcome.NotPaired::class.java)
        }
    }

    @Test fun updateIncompatibleIsMappedToItsOwnReason() {
        FakeAdbd(report = "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package app.fieldtick signatures do not match]\n").use { server ->
            val outcome = install(server) as AdbInstaller.InstallOutcome.Failed
            assertThat(outcome.reason).isEqualTo(AdbFailure.UPDATE_INCOMPATIBLE)
        }
    }

    @Test fun downgradeIsMappedToItsOwnReason() {
        FakeAdbd(report = "Failure [INSTALL_FAILED_VERSION_DOWNGRADE]\n").use { server ->
            val outcome = install(server) as AdbInstaller.InstallOutcome.Failed
            assertThat(outcome.reason).isEqualTo(AdbFailure.VERSION_DOWNGRADE)
        }
    }

    @Test fun reportParsingMapsKnownCodes() {
        fun reason(report: String) = (AdbInstaller.parseInstallReport(report) as AdbInstaller.InstallOutcome.Failed).reason
        assertThat(reason("Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]")).isEqualTo(AdbFailure.INSUFFICIENT_STORAGE)
        assertThat(reason("Failure [INSTALL_PARSE_FAILED_NO_CERTIFICATES]")).isEqualTo(AdbFailure.INVALID_PACKAGE)
        assertThat(reason("Failure [INSTALL_FAILED_INVALID_APK]")).isEqualTo(AdbFailure.INVALID_PACKAGE)
        assertThat(reason("Failure [INSTALL_FAILED_OLDER_SDK]")).isEqualTo(AdbFailure.OLDER_SDK)
        assertThat(reason("Failure [INSTALL_FAILED_NO_MATCHING_ABIS]")).isEqualTo(AdbFailure.REFUSED)
        assertThat(reason("")).isEqualTo(AdbFailure.NO_RESULT)
        assertThat(reason("what?")).isEqualTo(AdbFailure.REFUSED)
        assertThat(reason("Exception occurred while executing 'install':")).isEqualTo(AdbFailure.REFUSED)
        assertThat(AdbInstaller.parseInstallReport("Performing Streamed Install\nSuccess")).isInstanceOf(AdbInstaller.InstallOutcome.Success::class.java)
    }

    @Test fun nonApkAndOversizedFilesAreRefusedBeforeConnecting() {
        FakeAdbd().use { server ->
            val notApk = install(server, ByteArray(100)) as AdbInstaller.InstallOutcome.Failed
            assertThat(notApk.reason).isEqualTo(AdbFailure.NOT_AN_APK)
            val huge = apk((AdbInstaller.MAX_APK_BYTES + 1).toInt())
            val tooLarge = install(server, huge) as AdbInstaller.InstallOutcome.Failed
            assertThat(tooLarge.reason).isEqualTo(AdbFailure.TOO_LARGE)
            assertThat(server.destinations).isEmpty()
        }
    }

    @Test fun peerClosingMidTransferIsAConnectionLoss() {
        FakeAdbd(dropAfterBytes = 8_000).use { server ->
            val outcome = install(server) as AdbInstaller.InstallOutcome.Failed
            assertThat(outcome.reason).isAnyOf(AdbFailure.CONNECTION_LOST, AdbFailure.TIMEOUT)
            assertThat(outcome.reason).isEqualTo(AdbFailure.CONNECTION_LOST)
        }
    }

    @Test fun anUnacknowledgedTransferStallsOutWithATimeout() {
        FakeAdbd(ackChunks = 1).use { server ->
            val started = System.nanoTime()
            val outcome = install(server, ioMs = 700) as AdbInstaller.InstallOutcome.Failed
            assertThat(outcome.reason).isEqualTo(AdbFailure.TIMEOUT)
            assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(6_000)
        }
    }

    @Test fun silentPeerTimesOutTheHandshake() {
        FakeAdbd(silent = true).use { server ->
            val outcome = install(server, connectMs = 600) as AdbInstaller.InstallOutcome.Failed
            assertThat(outcome.reason).isEqualTo(AdbFailure.TIMEOUT)
        }
    }

    @Test fun refusedConnectionIsUnreachable() {
        val port = ServerSocket(0).use { it.localPort }
        val outcome = AdbInstaller.installApk("127.0.0.1", port, keyRing, apk(), connectTimeoutMs = 1_000) as AdbInstaller.InstallOutcome.Failed
        assertThat(outcome.reason).isEqualTo(AdbFailure.UNREACHABLE)
    }

    @Test fun cancelClosesTheSocketsAndReturnsPromptly() {
        FakeAdbd(report = null).use { server ->
            val token = AdbInstaller.CancelToken()
            val result = AtomicReference<AdbInstaller.InstallOutcome>()
            val worker = Thread { result.set(install(server, ioMs = 30_000, resultMs = 60_000, cancel = token)) }
            worker.start()
            Thread.sleep(500) // connected, all bytes sent, waiting for the (never coming) verdict
            val started = System.nanoTime()
            token.cancel()
            worker.join(5_000)
            assertThat(worker.isAlive).isFalse()
            assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(3_000)
            assertThat((result.get() as AdbInstaller.InstallOutcome.Failed).reason).isEqualTo(AdbFailure.CANCELLED)
            assertThat(server.awaitClientGone(3_000)).isTrue()
        }
    }

    @Test fun classicAuthWaitsForTheWearerToAllowTheKey() {
        // The watch shows "Allow debugging?" for a moment; the client must not give up at the normal timeout.
        FakeAdbd(classicAuth = FakeAdbd.ClassicAuth.ALLOW, authDelayMs = 1_200).use { server ->
            val outcome = install(server, connectMs = 600)
            assertThat(outcome).isInstanceOf(AdbInstaller.InstallOutcome.Success::class.java)
        }
    }

    @Test fun classicAuthDeclinedReportsNotPaired() {
        FakeAdbd(classicAuth = FakeAdbd.ClassicAuth.DENY).use { server ->
            assertThat(install(server)).isInstanceOf(AdbInstaller.InstallOutcome.NotPaired::class.java)
        }
    }

    @Test fun parsesPeerFeatures() {
        val client = AdbClient("127.0.0.1", 1, keyRing)
        assertThat(client.parseFeatures("device::ro.product.model=Watch;features=shell_v2,cmd,abb_exec\u0000".toByteArray()))
            .containsExactly("shell_v2", "cmd", "abb_exec")
        assertThat(client.parseFeatures("device::\u0000".toByteArray())).isEmpty()
    }

    @Test fun aWriteOnAClosedClientFailsWithAnIoExceptionNotANullPointer() {
        val client = AdbClient("127.0.0.1", 1, keyRing)
        val e = runCatching { client.sendOkay(1, 2) }.exceptionOrNull()
        assertThat(e).isInstanceOf(java.io.IOException::class.java)
    }
}
