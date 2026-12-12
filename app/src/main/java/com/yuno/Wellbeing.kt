package com.yuno

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * Watch time (Settings › Wellbeing): how long videos played today and on each earlier day of
 * this week, a daily limit that pauses playback, and a reminder to take a break after a long
 * sitting. The week starts on Sunday, and last week's numbers are dropped. Everything stays
 * on the phone.
 */
object Wellbeing {
    /** Daily limits offered, in minutes. 0 is off. */
    val limitChoices = listOf(0, 30, 60, 120, 180)
    /** Break reminders offered, in minutes of one sitting. 0 is off. */
    val breakChoices = listOf(0, 30, 45, 60, 90)

    private const val PREFS = "wellbeing"
    private const val KEY_LIMIT = "limit_minutes"
    private const val KEY_BREAK = "break_minutes"
    private const val KEY_DAY = "day"
    private const val KEY_SECONDS = "seconds"
    private const val KEY_EXTRA = "extra_seconds"

    private var prefs: android.content.SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    /** Seconds of the sitting that is going on now. */
    private var sitting = 0L
    /**
     * Seconds this limit lets the person watch past its own time, because they tapped Continue.
     * A new day starts again from zero.
     */
    private var extra = 0L

    var limitMinutes by mutableIntStateOf(0)
        private set
    var breakMinutes by mutableIntStateOf(0)
        private set
    /** Seconds watched today. */
    var today by mutableLongStateOf(0L)
        private set
    /**
     * Seconds watched on each day of this week, Sunday first and Saturday last. A day that has
     * not come yet is 0.
     */
    var week by mutableStateOf(List(7) { 0L })
        private set
    /**
     * True when today's time is past [limitMinutes]: the app stops playback and covers the page
     * with the limit screen. It stays true until the person taps Continue or a new day starts.
     */
    var limitHit by mutableStateOf(false)
        private set
    /** Seconds granted past the limit by Continue. A new limit screen waits this long again. */
    val grantSeconds = 10 * 60L
    /** True when this sitting is longer than [breakMinutes]; the app says so and clears it. */
    var breakDue by mutableStateOf(false)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        limitMinutes = prefs?.getInt(KEY_LIMIT, 0)?.takeIf { it in limitChoices } ?: 0
        breakMinutes = prefs?.getInt(KEY_BREAK, 0)?.takeIf { it in breakChoices } ?: 0
        loadToday()
    }

    fun setLimit(minutes: Int) {
        if (minutes !in limitChoices) return
        limitMinutes = minutes
        prefs?.edit()?.putInt(KEY_LIMIT, minutes)?.apply()
        limitHit = overLimit()
    }

    fun setBreak(minutes: Int) {
        if (minutes !in breakChoices) return
        breakMinutes = minutes
        prefs?.edit()?.putInt(KEY_BREAK, minutes)?.apply()
    }

    /** A video started or stopped playing. Counting runs only while one plays. */
    fun setPlaying(playing: Boolean) {
        if (playing) {
            if (job == null) job = scope.launch { count() }
        } else {
            job?.cancel()
            job = null
            save()
        }
    }

    /**
     * Continue on the limit screen: it goes away, watching carries on, and the screen comes back
     * after [grantSeconds] more.
     */
    fun continueWatching() {
        extra += grantSeconds
        limitHit = false
        prefs?.edit()?.putLong(KEY_EXTRA, extra)?.apply()
    }

    /** True when today's time has passed the limit plus whatever Continue has granted. */
    private fun overLimit(): Boolean = limitMinutes > 0 && today >= limitMinutes * 60L + extra

    /** The app has shown the break reminder. */
    fun clearBreak() {
        breakDue = false
    }

    /** Forgets every recorded day and stops counting this sitting. */
    fun reset() {
        sitting = 0
        today = 0
        week = List(7) { 0L }
        extra = 0
        limitHit = false
        prefs?.edit()?.clear()?.putLong(KEY_DAY, epochDay())?.putLong(KEY_SECONDS, 0)?.apply()
    }

    /** "1 h 20 min", "12 min", "Under a minute". */
    fun label(seconds: Long): String {
        val minutes = seconds / 60
        return when {
            minutes <= 0 -> "Under a minute"
            minutes < 60 -> "$minutes min"
            else -> "${minutes / 60} h ${(minutes % 60).toString().padStart(2, '0')} min"
        }
    }

    /** The short weekday of each day in [week]: Sunday first, Saturday last. */
    fun weekLabels(): List<String> {
        val sunday = LocalDate.now().minusDays(todaySlot().toLong())
        return (0..6).map { ahead ->
            sunday.plusDays(ahead.toLong()).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
        }
    }

    /** Where today sits in [week]: 0 is Sunday, 6 is Saturday. */
    fun todaySlot(): Int = LocalDate.now().dayOfWeek.value % 7

    /**
     * Seconds that one line of the seven-day chart stands for. The same line height is used
     * for every day, so two days of equal time always draw the same height. The smallest
     * line that keeps the tallest day within three lines wins: a light day stays short
     * instead of filling the chart.
     */
    fun chartStep(): Long {
        val peak = week.maxOrNull() ?: 0L
        return CHART_STEPS.firstOrNull { it * 3 >= peak } ?: CHART_STEPS.last()
    }

    /** "15 min", "1 h", for one line of the chart. */
    fun stepLabel(seconds: Long): String {
        val minutes = seconds / 60
        return if (minutes < 60) "$minutes min" else "${minutes / 60} h"
    }

    private val CHART_STEPS = listOf(5, 10, 15, 30, 60, 120, 180, 240, 360, 480, 720, 1440).map { it * 60L }

    private suspend fun count() {
        var ticks = 0
        while (true) {
            delay(1000)
            tick()
            // No time is counted while the limit screen holds the app: a video cannot play.
            if (limitHit) continue
            if (++ticks % 10 == 0) save()
        }
    }

    private fun tick() {
        rollOver()
        today += 1
        sitting += 1
        // Only today's bar moves. The other days keep the time they already had.
        week = week.toMutableList().also { it[todaySlot()] = today }
        if (!limitHit && overLimit()) {
            limitHit = true
            save()
        }
        if (breakMinutes > 0 && sitting >= breakMinutes * 60L) {
            sitting = 0
            breakDue = true
        }
    }

    private fun save() {
        val p = prefs ?: return
        val day = epochDay()
        val edit = p.edit()
            .putLong(KEY_DAY, day)
            .putLong(KEY_SECONDS, today)
            .putLong(KEY_EXTRA, extra)
            .putLong("d$day", today)
        // Only this week's days are kept: the chart has no room for more, and a new week starts
        // empty on Sunday.
        val sunday = day - todaySlot()
        p.all.keys
            .filter { it.length > 1 && it[0] == 'd' && (it.drop(1).toLongOrNull() ?: day) < sunday }
            .forEach { edit.remove(it) }
        edit.apply()
    }

    /**
     * A new day began while a video played. The old day keeps its own number, and today starts
     * at zero.
     */
    private fun rollOver() {
        val p = prefs ?: return
        val day = epochDay()
        val stored = p.getLong(KEY_DAY, day)
        if (stored == day) return
        val edit = p.edit().putLong(KEY_DAY, day).putLong(KEY_SECONDS, 0).putLong(KEY_EXTRA, 0)
        if (stored > 0) edit.putLong("d$stored", today)
        edit.apply()
        today = 0
        extra = 0
        limitHit = false
        loadWeek(day)
    }

    private fun loadToday() {
        val p = prefs ?: return
        val day = epochDay()
        today = if (p.getLong(KEY_DAY, day) == day) p.getLong(KEY_SECONDS, 0) else 0
        extra = if (p.getLong(KEY_DAY, day) == day) p.getLong(KEY_EXTRA, 0) else 0
        limitHit = overLimit()
        loadWeek(day)
    }

    /** Reads Sunday … Saturday of the week that holds [day] into [week]. */
    private fun loadWeek(day: Long) {
        val p = prefs ?: return
        val slot = todaySlot()
        val sunday = day - slot
        week = (0..6).map { index ->
            when {
                index == slot -> today
                index > slot -> 0L
                else -> p.getLong("d" + (sunday + index), 0L)
            }
        }
    }

    /** Days since 1970 in this phone's time zone, so a day starts at local midnight. */
    private fun epochDay(): Long = LocalDate.now().toEpochDay()
}
