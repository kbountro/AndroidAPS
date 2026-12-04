package app.aaps.plugins.aps.openAPSSMB

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class StepServiceTest {

    private val fiveMin = 300_000L
    private val t0 = 1_700_000_100_000L / fiveMin * fiveMin  // on a 5-minute mark, the middle of its block
    private val b0 = t0 / fiveMin

    init {
        StepService.clear()
    }

    @Test
    fun stepsLandInTheBlockTheyArriveInAndOnlyCompletedBlocksAreRead() {
        StepService.recordStepCount(10_000, t0)               // the first reading only sets the baseline
        StepService.recordStepCount(10_120, t0 + 60_000)
        StepService.recordStepCount(10_300, t0 + fiveMin)     // the next block
        StepService.recordStepCount(10_310, t0 + 2 * fiveMin) // the block being filled
        assertThat(StepService.completedBlocksAfter(0, t0 + 2 * fiveMin)).containsExactly(b0 to 120, b0 + 1 to 180).inOrder()
        assertThat(StepService.completedBlocksAfter(b0, t0 + 2 * fiveMin)).containsExactly(b0 + 1 to 180)
        assertThat(StepService.completedBlocksAfter(b0 + 1, t0 + 2 * fiveMin)).isEmpty()
    }

    @Test
    fun aRunningTotalThatStartsAgainCountsNothing() {
        StepService.recordStepCount(10_000, t0)
        StepService.recordStepCount(10_100, t0 + 60_000)
        StepService.recordStepCount(50, t0 + fiveMin)
        StepService.recordStepCount(80, t0 + fiveMin + 60_000)
        assertThat(StepService.completedBlocksAfter(0, t0 + 2 * fiveMin)).containsExactly(b0 to 100, b0 + 1 to 30).inOrder()
    }

    @Test
    fun keepsADayOfBlocksAndTheThreeHourCountSeesThreeHours() {
        StepService.recordStepCount(0, t0)
        for (i in 1..300) StepService.recordStepCount(100 * i, t0 + i * fiveMin)  // 100 steps in each of 25 hours of blocks
        val now = t0 + 300 * fiveMin
        val completed = StepService.completedBlocksAfter(0, now)
        assertThat(completed).hasSize(StepService.BLOCKS_TO_KEEP)
        assertThat(completed.first().first).isEqualTo(b0 + 300 - StepService.BLOCKS_TO_KEEP)
        assertThat(StepService.stepsInLastBlocks(36, now)).isEqualTo(3600)
        // the 30- and 60-minute counts still take the block being filled and the 5 or 11 before it
        assertThat(StepService.stepsInLastBlocks(6, now)).isEqualTo(600)
        assertThat(StepService.stepsInLastBlocks(12, now)).isEqualTo(1200)
    }
}
