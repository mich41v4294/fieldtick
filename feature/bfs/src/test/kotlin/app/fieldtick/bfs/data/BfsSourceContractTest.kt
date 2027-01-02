package app.fieldtick.bfs.data

import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.PoliteHttpClient
import app.fieldtick.community.data.RequestGate
import app.fieldtick.community.data.ResponseCache
import app.fieldtick.community.testkit.CommunitySourceContract
import app.fieldtick.map.GeoBounds

/** BfS against the shared [CommunitySource] contract. */
class BfsSourceContractTest : CommunitySourceContract() {
    override fun newSource(baseUrl: String, cache: ResponseCache, now: () -> Long, gate: RequestGate): CommunitySource =
        BfsRepository(PoliteHttpClient(baseUrl, gate = gate, now = now), cache, now)

    override fun pointsBody(): String = BfsFixtures.STATIONS
    override val minPoints = 3
    override val area = AreaQuery(GeoBounds(50.0, 12.0, 50.2, 12.4), 9.0)
}
