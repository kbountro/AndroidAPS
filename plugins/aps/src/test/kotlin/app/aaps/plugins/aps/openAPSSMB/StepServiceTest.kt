package app.aaps.plugins.aps.openAPSSMB

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class StepServiceTest {

    private val minute = 60_000L
    private val fiveMin = 300_000L
    private val t0 = 1_700_000_100_000L / fiveMin * fiveMin  // on a 5-minute mark: the middle of its block and of its minute
    private val m0 = t0 / minute

    init {
        StepService.clear()
    }

    @Test
    fun stepsLandInTheMinuteTheyArriveInAndOnlyCompletedMinutesAreRead() {
        StepService.recordStepCount(10_000, t0)                  // the first reading only sets the baseline
        StepService.recordStepCount(10_050, t0 + 10_000)
        StepService.recordStepCount(10_120, t0 + 20_000)         // the same minute
        StepService.recordStepCount(10_300, t0 + minute)         // the next minute
        StepService.recordStepCount(10_310, t0 + 2 * minute)     // the minute being filled
        assertThat(StepService.completedMinutesAfter(0, timeMs = t0 + 2 * minute)).containsExactly(m0 to 120, m0 + 1 to 180).inOrder()
        assertThat(StepService.completedMinutesAfter(m0, timeMs = t0 + 2 * minute)).containsExactly(m0 + 1 to 180)
        assertThat(StepService.completedMinutesAfter(m0 + 1, timeMs = t0 + 2 * minute)).isEmpty()
        // the 5-minute counts still add up the same steps
        assertThat(StepService.stepsInLastBlocks(6, t0 + 2 * minute)).isEqualTo(310)
    }

    @Test
    fun aRunningTotalThatStartsAgainCountsNothing() {
        StepService.recordStepCount(10_000, t0)
        StepService.recordStepCount(10_100, t0 + 10_000)
        StepService.recordStepCount(50, t0 + minute)
        StepService.recordStepCount(80, t0 + minute + 10_000)
        assertThat(StepService.completedMinutesAfter(0, timeMs = t0 + 2 * minute)).containsExactly(m0 to 100, m0 + 1 to 30).inOrder()
    }

    @Test
    fun theWatchMinutesAreKeptApartAndRepeatedCopiesChangeNothing() {
        StepService.recordStepCount(10_000, t0)
        StepService.recordStepCount(10_070, t0 + 10_000)                     // the phone: 70 steps in minute m0
        StepService.recordWatchMinutes(m0 + 1, listOf(0, 95, 110))           // the watch: minutes m0 - 1 .. m0 + 1
        StepService.recordWatchMinutes(m0 + 1, listOf(0, 95, 110))           // the same message again
        StepService.recordWatchMinutes(m0 + 2, listOf(95, 110, 120))         // 40 seconds on: one minute more
        val now = t0 + 3 * minute
        assertThat(StepService.latestWatchMinute()).isEqualTo(m0 + 2)
        assertThat(StepService.completedMinutesAfter(0, fromWatch = true, timeMs = now)).containsExactly(m0 to 95, m0 + 1 to 110, m0 + 2 to 120).inOrder()
        assertThat(StepService.completedMinutesAfter(m0, fromWatch = true, timeMs = now)).containsExactly(m0 + 1 to 110, m0 + 2 to 120).inOrder()
        assertThat(StepService.completedMinutesAfter(0, fromWatch = false, timeMs = now)).containsExactly(m0 to 70)
        // a minute the watch has sent but the phone's clock has not finished yet waits
        assertThat(StepService.completedMinutesAfter(0, fromWatch = true, timeMs = t0 + 2 * minute)).containsExactly(m0 to 95, m0 + 1 to 110).inOrder()
        // an empty message, or one from a watch app that sends no minutes, changes nothing
        StepService.recordWatchMinutes(0, emptyList())
        assertThat(StepService.latestWatchMinute()).isEqualTo(m0 + 2)
        // a restarted watch app sends zeros for the minutes it has forgotten: they do not erase what arrived before
        StepService.recordWatchMinutes(m0 + 2, listOf(0, 0, 0))
        assertThat(StepService.completedMinutesAfter(0, fromWatch = true, timeMs = now)).containsExactly(m0 to 95, m0 + 1 to 110, m0 + 2 to 120).inOrder()
    }

    @Test
    fun keepsADayOfWatchMinutes() {
        for (i in 1..1500) StepService.recordWatchMinutes(m0 + i, listOf(50))
        val completed = StepService.completedMinutesAfter(0, fromWatch = true, timeMs = t0 + 1501 * minute)
        assertThat(completed).hasSize(StepService.MINUTES_TO_KEEP + 1)
        assertThat(completed.first().first).isEqualTo(m0 + 1500 - StepService.MINUTES_TO_KEEP)
    }

    @Test
    fun keepsADayOfMinutesAndOfBlocksAndTheThreeHourCountSeesThreeHours() {
        StepService.recordStepCount(0, t0)
        for (i in 1..1500) StepService.recordStepCount(20 * i, t0 + i * minute)  // 20 steps in each of 25 hours of minutes
        val now = t0 + 1500 * minute
        val completed = StepService.completedMinutesAfter(0, timeMs = now)
        assertThat(completed).hasSize(StepService.MINUTES_TO_KEEP)
        assertThat(completed.first().first).isEqualTo(m0 + 1500 - StepService.MINUTES_TO_KEEP)
        // 5-minute blocks: the one being filled holds 3 minutes so far (centred blocks), the 35 before it 5 each
        assertThat(StepService.stepsInLastBlocks(36, now)).isEqualTo(20 * (3 + 35 * 5))
        assertThat(StepService.stepsInLastBlocks(6, now)).isEqualTo(20 * (3 + 5 * 5))
    }
}
