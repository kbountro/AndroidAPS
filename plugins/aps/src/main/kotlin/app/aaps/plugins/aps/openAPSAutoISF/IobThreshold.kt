package app.aaps.plugins.aps.openAPSAutoISF

import kotlin.math.max
import kotlin.math.min

/**
 * iobTH, the IOB that SMBs may fill: iob_threshold_percent of maxIOB, scaled by the profile percentage and by exercise
 * or activity (OpenAPSAutoISFPlugin.invoke). It applies whether or not SMBs depend on an even target. An SMB never takes
 * IOB above it, and none is given while IOB is at or above [RESUME_FRACTION] of it, so once SMBs have filled it they
 * resume only after IOB has fallen below that share: one SMB of at least 5% of iobTH, not the smallest bolus step every
 * time the loop runs at the threshold.
 */
internal object IobThreshold {

    /** SMBs are given only while IOB is below this share of the effective iobTH. */
    const val RESUME_FRACTION = 0.95

    /** True when IOB [iob] is at or above [RESUME_FRACTION] of the effective iobTH [threshold], U: no SMB now. */
    fun blocksSmb(iob: Double, threshold: Double): Boolean = iob >= RESUME_FRACTION * threshold

    /** [smb], U, cut so that IOB [iob] stays within the effective iobTH [threshold]; a null threshold (iobTH off) leaves it. */
    fun cap(smb: Double, iob: Double, threshold: Double?): Double = if (threshold == null) smb else min(smb, max(0.0, threshold - iob))
}
