package app.fieldtick.groupui

import app.fieldtick.groupui.model.Freshness
import app.fieldtick.groupui.model.GroupFormat
import app.fieldtick.groupui.model.GroupPalette
import app.fieldtick.groupui.model.InviteQr
import app.fieldtick.groupui.model.JoinCode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GroupFormatTest {
    private val now = 10_000_000L

    @Test fun `freshness windows`() {
        assertThat(GroupFormat.freshness(now - 30_000, now)).isEqualTo(Freshness.LIVE)
        assertThat(GroupFormat.freshness(now - 2 * 60_000, now)).isEqualTo(Freshness.LIVE)
        assertThat(GroupFormat.freshness(now - 4 * 60_000, now)).isEqualTo(Freshness.STALE)
        assertThat(GroupFormat.freshness(now - 11 * 60_000, now)).isEqualTo(Freshness.OFFLINE)
        assertThat(GroupFormat.freshness(null, now)).isEqualTo(Freshness.OFFLINE)
        // A clock that jumps back never produces a negative age.
        assertThat(GroupFormat.freshness(now + 5_000, now)).isEqualTo(Freshness.LIVE)
    }

    @Test fun `initial handles accents emoji and empties`() {
        assertThat(GroupFormat.initial("petr")).isEqualTo("P")
        assertThat(GroupFormat.initial("  Šárka")).isEqualTo("Š")
        assertThat(GroupFormat.initial("🙂 Jana")).isEqualTo("J")
        assertThat(GroupFormat.initial("")).isEqualTo("?")
    }

    @Test fun `clean name trims collapses and cuts`() {
        assertThat(GroupFormat.cleanName("  Alex   Novak ")).isEqualTo("Alex Novak")
        assertThat(GroupFormat.cleanName("x".repeat(40))).hasLength(GroupFormat.NAME_MAX)
        assertThat(GroupFormat.cleanName("   ")).isEmpty()
    }

    @Test fun `compass points wrap`() {
        assertThat(GroupFormat.compassPoint(0.0)).isEqualTo(0)
        assertThat(GroupFormat.compassPoint(44.0)).isEqualTo(1)
        assertThat(GroupFormat.compassPoint(359.0)).isEqualTo(0)
        assertThat(GroupFormat.compassPoint(-90.0)).isEqualTo(6)
        assertThat(GroupFormat.compassPoint(202.0)).isEqualTo(4)
    }

    @Test fun `join code normalises look-alikes and separators`() {
        assertThat(JoinCode.normalize("abcd-efgh")).isEqualTo("ABCDEFGH".replace("0", "0"))
        assertThat(JoinCode.normalize("O1IL 2345")).isEqualTo("01112345")
        assertThat(JoinCode.normalize("ABCD234")).isNull() // too short
        assertThat(JoinCode.normalize("ABCD2345U")).isNull() // too long
        assertThat(JoinCode.normalize("ABCD234U")).isNull() // U is not in the alphabet
        assertThat(JoinCode.filterInput("ab-cd 23456789")).isEqualTo("ABCD2345")
    }

    @Test fun `typed code is shown in groups of four`() {
        assertThat(GroupFormat.typedCodeForDisplay("ABCD2345")).isEqualTo("ABCD-2345")
    }

    @Test fun `invite qr is recognised only by prefix and shape`() {
        val ok = InviteQr.PREFIX + "A".repeat(80)
        assertThat(InviteQr.looksLikeInvite(ok)).isTrue()
        assertThat(InviteQr.looksLikeInvite("  $ok\n")).isTrue()
        assertThat(InviteQr.looksLikeInvite("https://example.org")).isFalse()
        assertThat(InviteQr.looksLikeInvite(InviteQr.PREFIX + "short")).isFalse()
        assertThat(InviteQr.looksLikeInvite(InviteQr.PREFIX + "A".repeat(2000))).isFalse()
        assertThat(InviteQr.looksLikeInvite(InviteQr.PREFIX + "A".repeat(40) + "<script>")).isFalse()
    }

    @Test fun `palette picks the next free colour`() {
        assertThat(GroupPalette.colours).hasSize(12)
        assertThat(GroupPalette.colours.toSet()).hasSize(12)
        assertThat(GroupPalette.nextFree(setOf(GroupPalette.colours[0]))).isEqualTo(GroupPalette.colours[1])
        assertThat(GroupPalette.nextFree(GroupPalette.colours.toSet())).isEqualTo(GroupPalette.colours[0])
    }
}
