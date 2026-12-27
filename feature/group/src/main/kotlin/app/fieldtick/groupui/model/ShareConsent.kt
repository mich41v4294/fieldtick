package app.fieldtick.groupui.model

/** Where data of a group outing is going when the user shares or exports a session. */
enum class ShareDestination {
    /** Friends or my own storage: a trip file for the group, my backup, a private export. Everything I hold, labelled by member. */
    PRIVATE,

    /** Anyone: Žhavá místa, public find cards, blurred public exports. Other members only if they allowed it. */
    PUBLIC,
}

enum class ExclusionReason { NOT_ALLOWED_PUBLIC }

data class ShareMember(val id: String, val name: String, val isMe: Boolean, val allowsPublicSharing: Boolean)

data class Exclusion(val member: ShareMember, val reason: ExclusionReason)

/** Whose tracks and finds a share includes, and who is left out and why (shown in the share sheet). */
data class ConsentDecision(val included: List<ShareMember>, val excluded: List<Exclusion>) {
    fun includes(memberId: String) = included.any { it.id == memberId }
}

/**
 * Consent filter for group outing data. My own data is always shareable. Other members' tracks and finds go into a
 * [ShareDestination.PUBLIC] destination only when that member allowed it (a flag in their signed profile, default
 * off); private destinations include everything this phone holds. Pure, so every share path uses the same rule.
 */
object ShareConsent {
    fun decide(members: List<ShareMember>, destination: ShareDestination): ConsentDecision {
        val included = ArrayList<ShareMember>()
        val excluded = ArrayList<Exclusion>()
        for (m in members) {
            if (m.isMe || destination == ShareDestination.PRIVATE || m.allowsPublicSharing) included += m
            else excluded += Exclusion(m, ExclusionReason.NOT_ALLOWED_PUBLIC)
        }
        return ConsentDecision(included, excluded)
    }

    /**
     * Whether one find of the outing may go to [destination] (GROUP_MODE.md section 15). Private destinations take every find
     * this phone holds. A public one needs BOTH the owner's consent (a friend's profile flag; always given for me) AND the
     * find's own signed `publishable` flag (the owner set it to Public; Group finds and finds of older peers are false). So my
     * own finds follow their own visibility and a friend's Group find never reaches Žhavá místa or any other public export.
     */
    fun findAllowed(owner: ShareMember?, publishable: Boolean, destination: ShareDestination): Boolean = when {
        owner == null -> false
        destination == ShareDestination.PRIVATE -> true
        else -> publishable && (owner.isMe || owner.allowsPublicSharing)
    }

    fun of(members: List<MemberUi>, destination: ShareDestination) =
        decide(members.filter { it.active || it.isMe }.map { ShareMember(it.id, it.name, it.isMe, it.allowsPublicSharing) }, destination)
}

/** Exports name members by display name only: never ids or keys, and an id-looking name is replaced. */
object ExportAttribution {
    private val hexId = Regex("^[0-9a-fA-F]{32}$")

    fun label(name: String): String {
        if (hexId.matches(name.trim())) return "?"
        val n = GroupFormat.cleanName(name)
        return n.ifEmpty { "?" }
    }
}
