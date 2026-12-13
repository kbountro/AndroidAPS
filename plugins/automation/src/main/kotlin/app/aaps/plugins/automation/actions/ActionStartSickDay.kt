package app.aaps.plugins.automation.actions

import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import app.aaps.core.interfaces.aps.SickDays
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import app.aaps.plugins.automation.elements.InputDouble
import app.aaps.plugins.automation.elements.InputPercent
import app.aaps.plugins.automation.elements.LabelWithElement
import app.aaps.plugins.automation.elements.LayoutBuilder
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import java.text.DecimalFormat
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Starts a sick day ([SickDays]): from now on AutoISF takes the basal rate times [percentage] and the ISF and the carb
 * ratio divided by it, as a profile switch percentage would, on top of any profile switch, until [ActionEndSickDay] or,
 * at the latest, after [hours]. A sick day already running is ended now and this one follows it: the insulin engine
 * counts them as one sick period, so starting it again extends it or changes its percentage.
 */
class ActionStartSickDay(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var preferences: Preferences
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var activePlugin: ActivePlugin
    @Inject lateinit var uiInteraction: UiInteraction
    @Inject lateinit var rxBus: RxBus

    var percentage = InputPercent(SickDays.DEFAULT_PERCENTAGE.toDouble())
    var hours = InputDouble(SickDays.DEFAULT_HOURS.toDouble(), 1.0, SickDays.MAX_HOURS.toDouble(), 1.0, DecimalFormat("0"))

    override fun friendlyName(): Int = R.string.start_sick_day
    override fun shortDescription(): String = rh.gs(R.string.start_sick_day_description, percentage.value.roundToInt(), hours.value.roundToInt())
    @DrawableRes override fun icon(): Int = app.aaps.core.ui.R.drawable.ic_actions_profileswitch_24dp

    override fun doAction(callback: Callback) {
        if (!activePlugin.activeAPS.supportsSickDays()) {
            callback.result(pumpEnactResultProvider.get().success(false).comment(R.string.sick_days_need_autoisf)).run()
            return
        }
        val now = dateUtil.now()
        val days = SickDays.decode(preferences.get(StringNonKey.SickDays)).started(now, percentage.value.roundToInt(), hours.value.roundToInt() * 60)
        preferences.put(StringNonKey.SickDays, days.encode())
        val sickDay = days.days.last()
        val text = rh.gs(app.aaps.core.ui.R.string.sick_day_until, sickDay.percentage, dateUtil.dateAndTimeString(sickDay.end))
        uiInteraction.addNotificationValidTo(Notification.SICK_DAY, now, text, Notification.INFO, sickDay.end)
        // the insulin on board counts the basal it adds from now on, and the loop's next run takes it
        rxBus.send(EventNewHistoryData(now, false))
        callback.result(pumpEnactResultProvider.get().success(true).comment(text)).run()
    }

    override fun hasDialog(): Boolean = true

    override fun generateDialog(root: LinearLayout) {
        LayoutBuilder()
            .add(LabelWithElement(rh, rh.gs(R.string.sick_day_percentage), "", percentage))
            .add(LabelWithElement(rh, rh.gs(R.string.sick_day_ends_after), "", hours))
            .build(root)
    }

    override fun toJSON(): String {
        val data = JSONObject()
            .put("percentage", percentage.value.roundToInt())
            .put("durationInHours", hours.value.roundToInt())
        return JSONObject()
            .put("type", this.javaClass.simpleName)
            .put("data", data)
            .toString()
    }

    override fun fromJSON(data: String): Action {
        val o = JSONObject(data)
        percentage.value = JsonHelper.safeGetInt(o, "percentage", SickDays.DEFAULT_PERCENTAGE).toDouble()
        hours.value = JsonHelper.safeGetInt(o, "durationInHours", SickDays.DEFAULT_HOURS).toDouble()
        return this
    }

    override fun isValid(): Boolean =
        percentage.value >= InputPercent.MIN && percentage.value <= InputPercent.MAX && hours.value >= 1.0 && hours.value <= SickDays.MAX_HOURS
}
