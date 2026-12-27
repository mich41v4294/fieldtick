package app.fieldtick.group.transport.nearby

import app.fieldtick.group.GroupHint

fun hintOf(n: Int) = GroupHint(ByteArray(8) { (n + it).toByte() })
fun mh(n: Int) = byteArrayOf(0, 0, 0, n.toByte())
fun infoOf(hint: GroupHint, member: Int) = EndpointInfo(hint.bytes, mh(member)).encode()

/** Records every call the transport makes and lets tests play the part of Google Play services. */
class FakeNearbyBackend(private val nowMs: () -> Long = { 0L }) : NearbyBackend {
    override var listener: NearbyListener? = null
    val calls = mutableListOf<String>()
    val timeline = mutableListOf<Pair<String, Long>>()
    var advertisingResult: NearbyResult = NearbyResult.Ok
    var discoveryResult: NearbyResult = NearbyResult.Ok
    var requestResult: NearbyResult = NearbyResult.Ok
    var sendResult: NearbyResult = NearbyResult.Ok
    var advertisedInfo: ByteArray? = null
    var advertisedLowPower: Boolean? = null
    val sent = mutableListOf<Pair<String, ByteArray>>()
    val accepted = mutableListOf<String>()
    val rejected = mutableListOf<String>()
    val requested = mutableListOf<String>()
    val disconnected = mutableListOf<String>()

    private fun rec(s: String) { calls += s; timeline += s to nowMs() }

    override suspend fun startAdvertising(endpointInfo: ByteArray, lowPower: Boolean): NearbyResult {
        rec("adv+"); advertisedInfo = endpointInfo; advertisedLowPower = lowPower; return advertisingResult
    }
    override fun stopAdvertising() { rec("adv-"); advertisedInfo = null }
    override suspend fun startDiscovery(lowPower: Boolean): NearbyResult { rec("disc+"); return discoveryResult }
    override fun stopDiscovery() { rec("disc-") }
    /** The endpoint info each connection request carried (what the peer's gate checks). */
    val requestedInfo = mutableMapOf<String, ByteArray>()
    override suspend fun requestConnection(localInfo: ByteArray, endpointId: String): NearbyResult { rec("req:$endpointId"); requested += endpointId; requestedInfo[endpointId] = localInfo; return requestResult }
    override suspend fun acceptConnection(endpointId: String): NearbyResult { rec("accept:$endpointId"); accepted += endpointId; return NearbyResult.Ok }
    override suspend fun rejectConnection(endpointId: String) { rec("reject:$endpointId"); rejected += endpointId }
    override suspend fun sendBytes(endpointId: String, bytes: ByteArray): NearbyResult { sent += endpointId to bytes; return sendResult }
    override fun disconnect(endpointId: String) { rec("disconnect:$endpointId"); disconnected += endpointId }
    override fun stopAll() { rec("stopAll") }

    fun count(prefix: String) = calls.count { it == prefix }
}
