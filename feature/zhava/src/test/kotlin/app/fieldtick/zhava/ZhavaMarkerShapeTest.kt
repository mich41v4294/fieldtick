package app.fieldtick.zhava

import app.fieldtick.community.data.MarkerShape
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ZhavaMarkerShapeTest {
    /** Own finds in the elevated band are diamonds, so a community place must not be one (it read as a find at high zoom). */
    @Test fun communityPlacesNeverUseTheDiamondOfOwnFinds() {
        assertThat(ZhavaSourceInfo.INFO.pointShape).isNotEqualTo(MarkerShape.DIAMOND)
    }
}
