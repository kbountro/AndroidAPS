package app.aaps.wear.wearStepCount

import android.content.Context
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.weardata.EventData.ActionStepsRate
import app.aaps.wear.AAPSLoggerTest
import com.google.common.truth.Truth.assertThat
import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.disposables.Disposable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.TimeUnit

internal class StepCountListenerTest {

    private val aapsLogger = AAPSLoggerTest()
    private val aapsSchedulers = object : AapsSchedulers {
        override val main: Scheduler = mock()
        override val io: Scheduler = mock()
        override val cpu: Scheduler = mock()
        override val newThread: Scheduler = mock()
    }
    private val schedule: Disposable = mock()
    private val sent = mutableListOf<ActionStepsRate>()
    private lateinit var listener: StepCountListener

    private val minute = 60_000L
    private val t0 = 1_700_000_100_000L / 300_000L * 300_000L  // on a 5-minute mark: the middle of its block and of its minute
    private val m0 = t0 / minute

    @BeforeEach
    fun create() {
        sent.clear()
        val ctx: Context = mock()  // no sensor manager: the steps come in through recordStepCount
        whenever(aapsSchedulers.io.schedulePeriodicallyDirect(any(), eq(40_000L), eq(40_000L), eq(TimeUnit.MILLISECONDS))).thenReturn(schedule)
        listener = StepCountListener(ctx, aapsLogger, aapsSchedulers)
        listener.sendStepsRate = { sent.addAll(it) }
    }

    @AfterEach
    fun cleanup() {
        listener.dispose()
        verify(schedule).dispose()
    }

    @Test
    fun stepsWithinAMinuteOfThePreviousCountStayInTheirMinute() {
        listener.recordStepCount(10_000, t0)                  // the first reading only sets the baseline
        listener.recordStepCount(10_050, t0 + 10_000)
        listener.recordStepCount(10_120, t0 + 20_000)
        listener.recordStepCount(10_300, t0 + minute)
        listener.send(t0 + 2 * minute)
        assertThat(sent.first().lastMinute).isEqualTo(m0 + 1)
        assertThat(sent.first().minuteSteps.takeLast(2)).containsExactly(120, 180).inOrder()
    }

    @Test
    fun stepsHandedOverLateAreSpreadOverTheTimeSinceThePreviousCount() {
        listener.recordStepCount(10_000, t0)
        listener.recordStepCount(10_500, t0 + 5 * minute)     // a watch that slept 5 minutes hands over 500 steps at once
        listener.send(t0 + 6 * minute)
        val message = sent.first()
        // half a minute each in the minutes the time starts and ends in, a whole one in each of the 4 between
        assertThat(message.lastMinute).isEqualTo(m0 + 5)
        assertThat(message.minuteSteps.takeLast(6)).containsExactly(50, 100, 100, 100, 100, 50).inOrder()
        // the last completed 5-minute block, minutes m0 - 2 to m0 + 2, holds its share, not all 500
        assertThat(message.steps5min).isEqualTo(250)
        assertThat(sent.last().steps30min).isEqualTo(500)
        // the total is kept exact for any count
        listener.recordStepCount(10_507, t0 + 5 * minute + 150_000)   // 7 steps over 150 seconds
        sent.clear()
        listener.send(t0 + 9 * minute)
        assertThat(sent.last().steps30min).isEqualTo(507)
    }

    @Test
    fun aCountIsPlacedAtTheTimeTheStepCounterStampedIt() {
        val now = t0 + 10 * minute
        val elapsed = 50_000_000_000_000L                                                                         // nanoseconds since boot
        assertThat(listener.eventTimeMillis(elapsed - 240_000_000_000L, elapsed, now)).isEqualTo(now - 4 * minute) // 4 minutes before it came
        assertThat(listener.eventTimeMillis(elapsed + 1_000_000_000L, elapsed, now)).isEqualTo(now)               // in the future: another clock
        assertThat(listener.eventTimeMillis(elapsed - 7_200_000_000_000L, elapsed, now)).isEqualTo(now)           // 2 hours ago: another clock
    }
}
