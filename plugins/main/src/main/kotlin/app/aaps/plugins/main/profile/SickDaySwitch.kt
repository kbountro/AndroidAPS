package app.aaps.plugins.main.profile

import app.aaps.core.interfaces.aps.SickDays
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.IntNonKey
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The profile page's sick-day switch ([SickDays]). Switched on, a sick day runs at [percentage] from now until switched
 * off. The percentage changed while one runs starts a sick day at the new one, following it, so that the two make one
 * sick period. While one runs, the sick period can be moved to have started earlier, up to a day back ([changeSince]), as
 * when the sickness began before the switch was switched on. Every change is kept in the preferences, shown on the home
 * screen, and has the insulin on board and all that is worked out from it calculated again from when it takes effect;
 * the loop's next run takes it.
 */
@Singleton
class SickDaySwitch @Inject constructor(
    private val preferences: Preferences,
    private val dateUtil: DateUtil,
    private val rxBus: RxBus,
    private val uiInteraction: UiInteraction,
    private val rh: ResourceHelper,
    private val activePlugin: ActivePlugin
) {

    /** Whether the APS applies sick days (AutoISF): otherwise one cannot be switched on. */
    fun available(): Boolean = activePlugin.activeAPS.supportsSickDays()

    /** The sick day running now, null if none. */
    fun running(): SickDays.SickDay? = days().runningAt(dateUtil.now())

    /** Where the sick period running now started, null if none runs. */
    fun runningSince(): Long? = days().periodStartAt(dateUtil.now())

    /** The earliest the running sick period can be moved to start ([changeSince]), null if none runs. */
    fun earliestSince(): Long? = days().earliestPeriodStart(dateUtil.now())

    /**
     * The running sick period moved to start at [since], held from [earliestSince] to now: the insulin on board and all
     * that is worked out from it count it from then on, calculated again from the earlier of its old and new start.
     */
    fun changeSince(since: Long) {
        val now = dateUtil.now()
        val days = days()
        val from = days.periodStartAt(now) ?: return
        val moved = days.withPeriodStart(now, since) ?: return
        val to = moved.periodStartAt(now) ?: return
        if (to == from) return
        save(moved, minOf(from, to))
        notify(moved.runningAt(now) ?: return, to)
    }

    /** The percentage the switch starts a sick day at. */
    val percentage: Int
        get() = preferences.get(IntNonKey.SickDayPercentage).coerceIn(SickDays.MIN_PERCENTAGE, SickDays.MAX_PERCENTAGE)

    /** Switched on: a sick day at [percentage] from now, unless one runs already. False if the APS does not apply them. */
    fun switchOn(): Boolean {
        if (!available()) return false
        if (running() == null) start()
        return true
    }

    /** Switched off: the running sick day ends now. */
    fun switchOff() {
        val now = dateUtil.now()
        val days = days().ended(now) ?: return
        save(days, now)
        uiInteraction.dismissNotification(Notification.SICK_DAY)
    }

    /**
     * [value] as the switch's percentage, if it is within the range; and if a sick day runs at another percentage, a
     * sick day at it from now, following that one.
     */
    fun changePercentage(value: Int) {
        if (value !in SickDays.MIN_PERCENTAGE..SickDays.MAX_PERCENTAGE) return
        preferences.put(IntNonKey.SickDayPercentage, value)
        val running = running() ?: return
        if (running.percentage != value) start()
    }

    private fun start() {
        val now = dateUtil.now()
        val days = days().started(now, percentage)
        save(days, now)
        notify(days.runningAt(now) ?: return, days.periodStartAt(now) ?: now)
    }

    private fun notify(sickDay: SickDays.SickDay, since: Long) =
        uiInteraction.addNotification(
            Notification.SICK_DAY, rh.gs(app.aaps.core.ui.R.string.sick_day_since, sickDay.percentage, dateUtil.dateAndTimeString(since)), Notification.INFO
        )

    /** Keeps [days] and has the insulin on board and all that is worked out from it calculated again from [from]. */
    private fun save(days: SickDays, from: Long) {
        preferences.put(StringNonKey.SickDays, days.encode())
        rxBus.send(EventNewHistoryData(from, false))
    }

    private fun days(): SickDays = SickDays.decode(preferences.get(StringNonKey.SickDays))

    companion object {

        /** The last time at or before [now] the local clock showed [hour]:[minute]: today's, or yesterday's if that is later. */
        fun lastAt(now: Long, hour: Int, minute: Int): Long {
            val time = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (time.timeInMillis > now) time.add(Calendar.DAY_OF_MONTH, -1)
            return time.timeInMillis
        }
    }
}
