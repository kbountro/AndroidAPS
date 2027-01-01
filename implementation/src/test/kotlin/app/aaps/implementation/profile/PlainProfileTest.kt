package app.aaps.implementation.profile

import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.model.data.TargetBlock
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.nsclient.ProcessedDeviceStatusData
import app.aaps.core.interfaces.rx.events.EventEffectiveProfileSwitchChanged
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

/**
 * The profile the computations read (ProfileFunction.getPlainProfile): the profile switch in force now, with its
 * percentage divided back out, read at any time's time of day, whatever was in force then.
 */
internal class PlainProfileTest : TestBaseWithProfile() {

    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var processedDeviceStatusData: ProcessedDeviceStatusData

    private val hour = 3600_000L
    private val fixedNow = 1_700_000_000_000L
    private val switchedAt = fixedNow - 24 * hour
    private val longAgo = fixedNow - 40 * hour

    /** The profile in force now: 1 U/h in the morning, 2 U/h in the afternoon, run at [percentage]. */
    private fun current(percentage: Int) = profileSwitch(
        timestamp = switchedAt, percentage = percentage,
        basal = listOf(Block(12 * hour, 1.0 * percentage / 100.0), Block(12 * hour, 2.0 * percentage / 100.0)),
        isf = 50.0 * 100.0 / percentage, ic = 10.0 * 100.0 / percentage
    )

    /** The profile in force before it: 0.5 U/h all day, at 100%. */
    private val before = profileSwitch(timestamp = longAgo - hour, percentage = 100, basal = listOf(Block(24 * hour, 0.5)), isf = 30.0, ic = 6.0)

    private fun profileSwitch(timestamp: Long, percentage: Int, basal: List<Block>, isf: Double, ic: Double) = EPS(
        timestamp = timestamp,
        basalBlocks = basal,
        isfBlocks = listOf(Block(24 * hour, isf)),
        icBlocks = listOf(Block(24 * hour, ic)),
        targetBlocks = listOf(TargetBlock(24 * hour, 100.0, 100.0)),
        glucoseUnit = GlucoseUnit.MGDL,
        originalProfileName = "",
        originalCustomizedName = "",
        originalTimeshift = 0,
        originalPercentage = percentage,
        originalDuration = 0,
        originalEnd = 0,
        iCfg = ICfg("", 6 * hour, 0)
    )

    /** What getEffectiveProfileSwitchActiveAt answers for the times from [switchedAt] on. */
    private var inForceNow: EPS = current(100)

    /** [ProfileFunctionImpl] with [current] in force from [switchedAt] on and [before] until then. */
    private fun profileFunction(percentage: Int): ProfileFunctionImpl {
        whenever(dateUtil.now()).thenReturn(fixedNow)
        inForceNow = current(percentage)
        whenever(persistenceLayer.getEffectiveProfileSwitchActiveAt(any())).thenAnswer { invocation ->
            if (invocation.getArgument<Long>(0) >= switchedAt) inForceNow else before
        }
        return ProfileFunctionImpl(
            aapsLogger, preferences, rxBus, rh, activePlugin, persistenceLayer, dateUtil, config, hardLimits, aapsSchedulers, fabricPrivacy,
            processedDeviceStatusData
        )
    }

    @Test
    fun thePercentageIsDividedBackOutOfTheProfileInForce() {
        val sut = profileFunction(150)
        val inForce = ProfileSealed.EPS(current(150), null)
        val plain = sut.getPlainProfile(fixedNow)!!
        // the basal rates at 100%, and the ISF and the carb ratios, which the percentage divides, back up
        assertThat(plain.getBasal(fixedNow)).isWithin(1e-9).of(inForce.getBasal(fixedNow) / 1.5)
        assertThat(plain.getIsfMgdlTimeFromMidnight(0)).isWithin(1e-9).of(inForce.getIsfMgdlTimeFromMidnight(0) * 1.5)
        assertThat(plain.getIcTimeFromMidnight(0)).isWithin(1e-9).of(inForce.getIcTimeFromMidnight(0) * 1.5)
        // the same rates the profile itself asks for
        assertThat(plain.getBasal(fixedNow)).isWithin(1e-9).of(ProfileSealed.EPS(current(100), null).getBasal(fixedNow))
        // and its own time of day, morning and afternoon apart
        assertThat(plain.getBasal(fixedNow + 6 * hour) / plain.getBasal(fixedNow)).isWithin(1e-9).of(inForce.getBasal(fixedNow + 6 * hour) / inForce.getBasal(fixedNow))
    }

    @Test
    fun atOneHundredPercentItIsTheProfileInForceItself() {
        val sut = profileFunction(100)
        assertThat(sut.getPlainProfile(fixedNow)).isEqualTo(sut.getProfile(fixedNow))
    }

    @Test
    fun aTimeBeforeTheSwitchIsReadWithTheProfileInForceNow() {
        val sut = profileFunction(150)
        val plain = sut.getPlainProfile(longAgo)!!
        val inForceThen = sut.getProfile(longAgo)!!
        // what was in force then is 0.5 U/h; the plain profile asks for what today's profile asks for at that time of day
        assertThat(inForceThen.getBasal(longAgo)).isWithin(1e-9).of(0.5)
        assertThat(plain.getBasal(longAgo)).isWithin(1e-9).of(ProfileSealed.EPS(current(100), null).getBasal(longAgo))
        assertThat(plain.getBasal(longAgo)).isNotWithin(1e-9).of(0.5)
        // the same profile answers for every time, and is built once
        assertThat(sut.getPlainProfile(longAgo)).isSameInstanceAs(sut.getPlainProfile(fixedNow))
    }

    @Test
    fun aSwitchToAnotherProfileHasTheHistoryWorkedOutAgain() {
        val sut = profileFunction(100)
        sut.getPlainProfile(fixedNow) // what the computations have been reading until now
        val workedOutAgainFrom = mutableListOf<Long>()
        val listening = rxBus.toObservable(EventNewHistoryData::class.java).subscribe { workedOutAgainFrom.add(it.oldDataTimestamp) }

        // another profile at the same percentage: everything over time is worked out again, from the start
        inForceNow = before.copy(timestamp = fixedNow)
        rxBus.send(EventEffectiveProfileSwitchChanged(fixedNow))
        assertThat(workedOutAgainFrom).containsExactly(0L)
        listening.dispose()
    }

    @Test
    fun aChangedPercentageHasTheHistoryWorkedOutAgain() {
        val sut = profileFunction(150)
        sut.getPlainProfile(fixedNow)
        val workedOutAgainFrom = mutableListOf<Long>()
        val listening = rxBus.toObservable(EventNewHistoryData::class.java).subscribe { workedOutAgainFrom.add(it.oldDataTimestamp) }

        // The same profile at another percentage: the basal of the minutes a percentage runs is counted against the
        // rate it runs at and falls back to the profile's own rate, the past included, once it is over, so everything
        // over time is worked out again - while the plain profile itself stays the profile's own rate.
        inForceNow = current(80).copy(timestamp = fixedNow)
        rxBus.send(EventEffectiveProfileSwitchChanged(fixedNow))
        assertThat(workedOutAgainFrom).containsExactly(0L)
        assertThat(sut.getPlainProfile(fixedNow)!!.getBasal(fixedNow)).isWithin(1e-9).of(ProfileSealed.EPS(current(100), null).getBasal(fixedNow))

        // and that same switch once more, which changes nothing: what is worked out stands
        workedOutAgainFrom.clear()
        rxBus.send(EventEffectiveProfileSwitchChanged(fixedNow))
        assertThat(workedOutAgainFrom).isEmpty()
        listening.dispose()
    }
}
