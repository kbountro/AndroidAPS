package app.aaps.core.interfaces.overview

import android.content.Context
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import app.aaps.core.data.model.GV
import app.aaps.core.interfaces.graph.Scale
import app.aaps.core.interfaces.graph.SeriesData

interface OverviewData {

    var rangeToDisplay: Int // for graph
    var toTime: Long  // current time rounded up to 1 hour
    var fromTime: Long // toTime - range
    var endTime: Long // toTime + predictions

    fun reset()
    fun initRange()
    /*
     * PUMP STATUS
     */

    var pumpStatus: String

    /*
     * CALC PROGRESS
     */

    var calcProgressPct: Int

    /*
     * TEMPORARY BASAL
     */

    fun temporaryBasalText(): String
    fun temporaryBasalDialogText(): String
    @DrawableRes fun temporaryBasalIcon(): Int
    @AttrRes fun temporaryBasalColor(context: Context?): Int

    /*
     * EXTENDED BOLUS
    */
    fun extendedBolusText(): String
    fun extendedBolusDialogText(): String

    /*
     * Graphs
     */

    var bgReadingsArray: List<GV>
    var maxBgValue: Double
    var bucketedGraphSeries: SeriesData
    var bgReadingGraphSeries: SeriesData
    var predictionsGraphSeries: SeriesData

    val basalScale: Scale
    var baseBasalGraphSeries: SeriesData
    var tempBasalGraphSeries: SeriesData
    var basalLineGraphSeries: SeriesData
    var absoluteBasalGraphSeries: SeriesData

    var temporaryTargetSeries: SeriesData
    var runningModesSeries: SeriesData

    var maxIAValue: Double
    val actScale: Scale
    var activitySeries: SeriesData
    var activityPredictionSeries: SeriesData

    // the same with the working muscle's uptake counted as insulin too: the whole of what the loop acts on, U a minute
    var activityTotalSeries: SeriesData
    var activityTotalPredictionSeries: SeriesData

    var maxBgParabolaValue: Double
    val bgParabolaScale: Scale
    var bgParabolaSeries: SeriesData
    var bgParabolaPredictionSeries: SeriesData

    var maxEpsValue: Double
    val epsScale: Scale
    var epsSeries: SeriesData
    var maxTreatmentsValue: Double
    var treatmentsSeries: SeriesData
    var maxTherapyEventValue: Double
    var therapyEventSeries: SeriesData

    var maxIobValueFound: Double
    val iobScale: Scale
    var iobSeries: SeriesData
    var absIobSeries: SeriesData
    var iobPredictions1Series: SeriesData

    var maxBGIValue: Double
    val bgiScale: Scale
    var minusBgiSeries: SeriesData
    var minusBgiHistSeries: SeriesData

    var maxCobValueFound: Double
    val cobScale: Scale
    var cobSeries: SeriesData
    var cobMinFailOverSeries: SeriesData

    var maxDevValueFound: Double
    val devScale: Scale
    var deviationsSeries: SeriesData

    var maxRatioValueFound: Double                    //even if sens data equals 0 for all the period, minimum scale is between 95% and 105%
    var minRatioValueFound: Double
    val ratioScale: Scale
    var ratioSeries: SeriesData

    var maxVarSensValueFound: Double
    var minVarSensValueFound: Double
    val varSensScale: Scale
    var varSensSeries: SeriesData

    var maxFromMaxValueFound: Double
    var maxFromMinValueFound: Double
    val dsMaxScale: Scale
    val dsMinScale: Scale
    var dsMaxSeries: SeriesData
    var dsMinSeries: SeriesData
    var heartRateScale: Scale
    var heartRateGraphSeries: SeriesData
    var stepsForScale: Scale
    var stepsCountGraphSeries: SeriesData

    // AutoISF interim results
    var maxIobThValueFound: Double
    var minIobThValueFound: Double
    val iobThScale: Scale
    var iobThSeries: SeriesData
    var maxAcceIsfValueFound: Double
    var minAcceIsfValueFound: Double
    val acceIsfScale: Scale
    var acceIsfSeries: SeriesData
    var maxBgIsfValueFound: Double
    var minBgIsfValueFound: Double
    val bgIsfScale: Scale
    var bgIsfSeries: SeriesData
    var maxPpIsfValueFound: Double
    var minPpIsfValueFound: Double
    val ppIsfScale: Scale
    var ppIsfSeries: SeriesData
    var maxDuraIsfValueFound: Double
    var minDuraIsfValueFound: Double
    val duraIsfScale: Scale
    var duraIsfSeries: SeriesData
    var maxFinalIsfValueFound: Double
    var minFinalIsfValueFound: Double
    val finalIsfScale: Scale
    var finalIsfSeries: SeriesData

    // AutoISF activity curve: the effort's uptake (the Physical activity graph), mg/dL per hour, as the CGM shows it, as
    // the muscle took it up and as the loop expects it ahead; and the recovery ratio the basal rate, the ISF and iobTH
    // take, drawn among the other ISF factors
    var maxActivityEffortValueFound: Double
    val activityEffortScale: Scale
    var activityEffortSeries: SeriesData
    var activityEffortBloodSeries: SeriesData
    var activityEffortForecastSeries: SeriesData
    var maxActivityIsfValueFound: Double
    val activityIsfScale: Scale
    var activityIsfSeries: SeriesData
}
