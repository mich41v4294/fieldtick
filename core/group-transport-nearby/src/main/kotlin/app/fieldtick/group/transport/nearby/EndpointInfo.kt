package app.fieldtick.group.transport.nearby

/**
 * What a FieldTick phone advertises as its Nearby "endpoint info" (design 3.2): `[u8 v=1][8B hint][4B memberHint]`,
 * 13 bytes, binary. Strangers see an opaque tag: no group id, no member id, no name. Both tags rotate with the
 * 6 h time bucket, so the advertisement cannot be used to track a person across days or groups.
 */
class EndpointInfo(val hint: ByteArray, val memberHint: ByteArray) {
    init {
        require(hint.size == HINT_BYTES) { "hint must be $HINT_BYTES bytes" }
        require(memberHint.size == MEMBER_HINT_BYTES) { "memberHint must be $MEMBER_HINT_BYTES bytes" }
    }

    fun encode(): ByteArray = ByteArray(SIZE).also {
        it[0] = VERSION
        hint.copyInto(it, 1)
        memberHint.copyInto(it, 1 + HINT_BYTES)
    }

    override fun equals(other: Any?) = other is EndpointInfo && hint.contentEquals(other.hint) && memberHint.contentEquals(other.memberHint)
    override fun hashCode() = hint.contentHashCode() * 31 + memberHint.contentHashCode()

    companion object {
        const val VERSION: Byte = 1
        const val HINT_BYTES = 8
        const val MEMBER_HINT_BYTES = 4
        const val SIZE = 1 + HINT_BYTES + MEMBER_HINT_BYTES

        /** Null for anything that is not a version-1 FieldTick tag (other apps' endpoints, truncated or future formats). */
        fun parse(bytes: ByteArray?): EndpointInfo? {
            if (bytes == null || bytes.size != SIZE || bytes[0] != VERSION) return null
            return EndpointInfo(bytes.copyOfRange(1, 1 + HINT_BYTES), bytes.copyOfRange(1 + HINT_BYTES, SIZE))
        }
    }
}
