package app.aaps.plugins.automation.actions

import androidx.annotation.DrawableRes
import app.aaps.core.interfaces.aps.SickDays
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.automation.R
import dagger.android.HasAndroidInjector
import javax.inject.Inject

/**
 * Ends the sick day [ActionStartSickDay] started, now: the insulin need is the profile's again, and the insulin the sick
 * day added and is still on board counts as insulin on board, as when a profile switch percentage ends.
 */
class ActionEndSickDay(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var preferences: Preferences
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var uiInteraction: UiInteraction
    @Inject lateinit var rxBus: RxBus

    override fun friendlyName(): Int = R.string.end_sick_day
    override fun shortDescription(): String = rh.gs(R.string.end_sick_day)
    @DrawableRes override fun icon(): Int = R.drawable.ic_stop_24dp

    override fun doAction(callback: Callback) {
        val now = dateUtil.now()
        val days = SickDays.decode(preferences.get(StringNonKey.SickDays)).ended(now)
        if (days == null) {
            callback.result(pumpEnactResultProvider.get().success(false).comment(R.string.no_sick_day_running)).run()
            return
        }
        preferences.put(StringNonKey.SickDays, days.encode())
        uiInteraction.dismissNotification(Notification.SICK_DAY)
        rxBus.send(EventNewHistoryData(now, false))
        callback.result(pumpEnactResultProvider.get().success(true).comment(R.string.sick_day_ended)).run()
    }

    override fun isValid(): Boolean = true
}
