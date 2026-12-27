package app.fieldtick.groupui

import app.fieldtick.groupui.model.ExclusionReason
import app.fieldtick.groupui.model.ExportAttribution
import app.fieldtick.groupui.model.ShareConsent
import app.fieldtick.groupui.model.ShareDestination
import app.fieldtick.groupui.model.ShareMember
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ShareConsentTest {
    private val members = listOf(
        ShareMember("me", "Alex", isMe = true, allowsPublicSharing = false),
        ShareMember("p", "Petr", isMe = false, allowsPublicSharing = true),
        ShareMember("j", "Jana", isMe = false, allowsPublicSharing = false),
    )

    @Test fun `a find goes public only with the owner's consent and its own publishable flag`() {
        val (me, petr, jana) = members // Petr allows public sharing, Jana does not
        for (owner in members) for (flag in listOf(true, false)) {
            assertThat(ShareConsent.findAllowed(owner, flag, ShareDestination.PRIVATE)).isTrue()
        }
        assertThat(ShareConsent.findAllowed(petr, publishable = true, ShareDestination.PUBLIC)).isTrue()
        assertThat(ShareConsent.findAllowed(petr, publishable = false, ShareDestination.PUBLIC)).isFalse() // a Group find
        assertThat(ShareConsent.findAllowed(jana, publishable = true, ShareDestination.PUBLIC)).isFalse()
        assertThat(ShareConsent.findAllowed(jana, publishable = false, ShareDestination.PUBLIC)).isFalse()
        // my own finds follow their own visibility, whatever my profile flag says
        assertThat(ShareConsent.findAllowed(me, publishable = true, ShareDestination.PUBLIC)).isTrue()
        assertThat(ShareConsent.findAllowed(me, publishable = false, ShareDestination.PUBLIC)).isFalse()
        // an owner this phone cannot identify: never, not even privately
        assertThat(ShareConsent.findAllowed(null, publishable = true, ShareDestination.PUBLIC)).isFalse()
        assertThat(ShareConsent.findAllowed(null, publishable = true, ShareDestination.PRIVATE)).isFalse()
    }

    @Test fun `private destinations include everyone`() {
        val d = ShareConsent.decide(members, ShareDestination.PRIVATE)
        assertThat(d.included.map { it.name }).containsExactly("Alex", "Petr", "Jana")
        assertThat(d.excluded).isEmpty()
    }

    @Test fun `public destinations keep my data and consenting members only`() {
        val d = ShareConsent.decide(members, ShareDestination.PUBLIC)
        assertThat(d.included.map { it.name }).containsExactly("Alex", "Petr")
        assertThat(d.excluded.single().member.name).isEqualTo("Jana")
        assertThat(d.excluded.single().reason).isEqualTo(ExclusionReason.NOT_ALLOWED_PUBLIC)
        assertThat(d.includes("j")).isFalse()
        assertThat(d.includes("me")).isTrue()
    }

    @Test fun `nobody consenting leaves only my own data public`() {
        val d = ShareConsent.decide(members.map { if (it.isMe) it else it.copy(allowsPublicSharing = false) }, ShareDestination.PUBLIC)
        assertThat(d.included.map { it.id }).containsExactly("me")
    }

    @Test fun `attribution is the display name only`() {
        assertThat(ExportAttribution.label("  Petr  ")).isEqualTo("Petr")
        assertThat(ExportAttribution.label("0123456789abcdef0123456789abcdef")).isEqualTo("?")
        assertThat(ExportAttribution.label("")).isEqualTo("?")
    }

    @Test fun `the member list of the ui maps the signed consent flag and skips former members`() {
        val ui = listOf(
            app.fieldtick.groupui.model.MemberUi("me", "Alex", 0, isMe = true),
            app.fieldtick.groupui.model.MemberUi("p", "Petr", 0, allowsPublicSharing = true),
            app.fieldtick.groupui.model.MemberUi("j", "Jana", 0, allowsPublicSharing = false),
            app.fieldtick.groupui.model.MemberUi("x", "Gone", 0, standing = app.fieldtick.groupui.model.MemberStanding.LEFT, allowsPublicSharing = true),
        )
        val d = ShareConsent.of(ui, ShareDestination.PUBLIC)
        assertThat(d.included.map { it.id }).containsExactly("me", "p").inOrder()
        assertThat(d.excluded.map { it.member.name }).containsExactly("Jana")
        assertThat(ShareConsent.of(ui, ShareDestination.PRIVATE).included.map { it.id }).containsExactly("me", "p", "j").inOrder()
    }

    @Test fun `my own flag never matters for my own data`() {
        val d = ShareConsent.decide(listOf(ShareMember("me", "Alex", true, false)), ShareDestination.PUBLIC)
        assertThat(d.includes("me")).isTrue()
    }
}
