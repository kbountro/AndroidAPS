package app.aaps.plugins.aps.openAPSAutoISF

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class IobThresholdTest {

    @Test
    fun smbsStopAt95PercentOfIobTh() {
        // Effective iobTH 2.4 U: SMBs only below 2.28 U.
        assertThat(IobThreshold.blocksSmb(2.279, 2.4)).isFalse()
        assertThat(IobThreshold.blocksSmb(2.281, 2.4)).isTrue()
        assertThat(IobThreshold.blocksSmb(2.35, 2.4)).isTrue()
        assertThat(IobThreshold.blocksSmb(2.6, 2.4)).isTrue()
        // Insulin withheld by zero temps leaves IOB negative, far below it.
        assertThat(IobThreshold.blocksSmb(-0.4, 2.4)).isFalse()
    }

    @Test
    fun anSmbNeverTakesIobPastIobTh() {
        // 0.5 U fits under 2.4 U from 1.8 U; 0.8 U is cut to the 0.6 U left; above iobTH nothing is left.
        assertThat(IobThreshold.cap(0.5, 1.8, 2.4)).isWithin(1e-12).of(0.5)
        assertThat(IobThreshold.cap(0.8, 1.8, 2.4)).isWithin(1e-12).of(0.6)
        assertThat(IobThreshold.cap(0.3, 2.5, 2.4)).isEqualTo(0.0)
        // Once SMBs resume, below 95%, there is room for at least 5% of iobTH: 0.12 U of 2.4 U.
        assertThat(IobThreshold.cap(1.0, 2.279, 2.4)).isAtLeast(0.12)
    }

    @Test
    fun withIobThOffTheSmbIsLeftAsItIs() {
        assertThat(IobThreshold.cap(0.8, 5.0, null)).isEqualTo(0.8)
    }
}
