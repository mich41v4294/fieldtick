package app.fieldtick.safecast.data

import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.PoliteHttpClient
import app.fieldtick.community.data.RequestGate
import app.fieldtick.community.data.ResponseCache
import app.fieldtick.community.testkit.CommunitySourceContract
import app.fieldtick.map.GeoBounds

/** Safecast against the shared [CommunitySource] contract. */
class SafecastSourceContractTest : CommunitySourceContract() {
    override fun newSource(baseUrl: String, cache: ResponseCache, now: () -> Long, gate: RequestGate): CommunitySource =
        SafecastRepository(PoliteHttpClient(baseUrl, PoliteHttpClient.userAgent("1.0"), gate = gate, now = now), cache, now)

    override fun pointsBody(): String = SafecastFixtures.MEASUREMENTS
    override val minPoints = 4
    override val area = AreaQuery(GeoBounds(49.69, 13.93, 49.71, 13.97), 14.0)
}
