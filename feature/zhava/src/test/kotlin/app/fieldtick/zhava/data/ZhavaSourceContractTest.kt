package app.fieldtick.zhava.data

import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.RequestGate
import app.fieldtick.community.data.ResponseCache
import app.fieldtick.community.testkit.CommunitySourceContract
import app.fieldtick.map.GeoBounds

/** Žhavá místa against the shared [CommunitySource] contract (fixtures: src/test/resources/zhava). */
class ZhavaSourceContractTest : CommunitySourceContract() {
    override fun newSource(baseUrl: String, cache: ResponseCache, now: () -> Long, gate: RequestGate): CommunitySource =
        ZhavaRepository(ZhavaApi(baseUrl, ZhavaApi.userAgent("1.0"), gate = gate, now = now), cache, now)

    override fun pointsBody(): String = Fixtures.text("points_array.json")
    override val minPoints = 1
    override val area = AreaQuery(GeoBounds(49.0, 13.0, 51.0, 16.0), 9.0)
}
