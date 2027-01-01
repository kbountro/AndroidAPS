package app.aaps.plugins.main.iob.iobCobCalculator

import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.insulin.TsunamiIobEngine
import app.aaps.core.interfaces.insulin.TsunamiIobResult
import app.aaps.core.interfaces.profile.Profile
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * The totals [TsunamiAwareIobCobCalculator] keeps for past times are of the engine's result generation
 * ([TsunamiIobEngine.resultVersion]), so that a past time is worked out again once the engine has dropped its own
 * results - after a change to the history, to the profile every minute is counted against, or to a model setting.
 */
internal class TsunamiAwareIobCobCalculatorTest : TestBase() {

    private val past = 1_700_000_000_000L // before any time this test runs at

    private class FakeEngine : TsunamiIobEngine {

        var iob = 0.0
        /** The baselines asked for, true where the percentage in force counts in them. */
        val askedWith = mutableListOf<Boolean>()
        private var version = 0

        override val isActive: Boolean = true
        override val resultVersion: Int get() = version
        override fun resetCache() {
            version++
        }

        override fun resultAt(toTime: Long, sensitivityRatio: Double, assumeZeroTempAfter: Long, countThePercentageInForce: Boolean): TsunamiIobResult {
            askedWith.add(countThePercentageInForce)
            return TsunamiIobResult(
                bolusTotal = IobTotal(toTime).also { it.iob = iob },
                extBolusTotal = IobTotal(toTime),
                profileBaselineTotal = IobTotal(toTime),
                basalNetTotal = IobTotal(toTime),
                basalNetAutoTotal = IobTotal(toTime)
            )
        }

        override fun calculateIobFromBolusToTime(toTime: Long): IobTotal = IobTotal(toTime)
        override fun calculateAbsoluteIobFromBaseBasals(toTime: Long): IobTotal = IobTotal(toTime)
        override fun calculateIobToTimeFromTempBasalsIncludingConvertedExtended(toTime: Long): IobTotal = IobTotal(toTime)
        override fun calculateNetBasalAuto(toTime: Long, sensitivityRatio: Double): IobTotal = IobTotal(toTime)
    }

    @Test
    fun aPastTimeIsWorkedOutAgainOnceTheEngineHasDroppedItsResults() {
        val ads = mock<AutosensDataStore>()
        whenever(ads.roundUpTime(any())).thenAnswer { invocation -> invocation.getArgument<Long>(0) }
        val plugin = mock<IobCobCalculatorPlugin>()
        whenever(plugin.ads).thenReturn(ads)
        val engine = FakeEngine()
        val sut = TsunamiAwareIobCobCalculator(plugin, engine, mock(), mock())
        val profile = mock<Profile>()

        engine.iob = 1.0
        assertThat(sut.calculateFromTreatmentsAndTemps(past, profile).iob).isWithin(1e-9).of(1.0)

        // the same generation: a past time keeps what it was worked out as, without asking the engine again
        engine.iob = 2.0
        assertThat(sut.calculateFromTreatmentsAndTemps(past, profile).iob).isWithin(1e-9).of(1.0)

        // the engine has dropped its results, so the totals kept here go with them
        engine.resetCache()
        assertThat(sut.calculateFromTreatmentsAndTemps(past, profile).iob).isWithin(1e-9).of(2.0)

        // and the new generation is kept again
        engine.iob = 3.0
        assertThat(sut.calculateFromTreatmentsAndTemps(past, profile).iob).isWithin(1e-9).of(2.0)
    }

    @Test
    fun theHistoryBrowsersCopyAsksForTheProfilesOwnRate() {
        val ads = mock<AutosensDataStore>()
        whenever(ads.roundUpTime(any())).thenAnswer { invocation -> invocation.getArgument<Long>(0) }
        val plugin = mock<IobCobCalculatorPlugin>()
        whenever(plugin.ads).thenReturn(ads)
        val engine = FakeEngine()
        val profile = mock<Profile>()

        // the running app counts a profile switch percentage in force in the basal baseline
        TsunamiAwareIobCobCalculator(plugin, engine, mock(), mock()).calculateFromTreatmentsAndTemps(past, profile)
        assertThat(engine.askedWith).containsExactly(true)

        // the history browser's own copy never does
        engine.askedWith.clear()
        TsunamiAwareIobCobCalculator(plugin, engine, mock(), mock())
            .apply { atTheNormalPercentage = true }
            .calculateFromTreatmentsAndTemps(past, profile)
        assertThat(engine.askedWith).containsExactly(false)
    }
}
