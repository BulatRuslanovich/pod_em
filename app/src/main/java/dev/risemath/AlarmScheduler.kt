package dev.risemath

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.risemath.data.BOOK
import dev.risemath.data.loadBook
import dev.risemath.data.persistBook
import dev.risemath.data.prefs
import dev.risemath.domain.Book
import dev.risemath.domain.WakeCheck
import java.time.ZonedDateTime

const val RING_CHANNEL = "wake"
const val CHECK_CHANNEL = "wake-check"
private const val ASK = "dev.risemath.ASK"
private const val CONFIRM = "dev.risemath.CONFIRM"
private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

val Context.alarms get() = getSystemService(AlarmManager::class.java)!!
val Context.notifications get() = getSystemService(NotificationManager::class.java)!!
val Context.canSchedule get() = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
val Context.canPopUp get() = Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent()
val Context.hasNotifications get() = notifications.areNotificationsEnabled() &&
    (notifications.getNotificationChannel(RING_CHANNEL)?.importance ?: 0) >= NotificationManager.IMPORTANCE_HIGH

fun Context.ensureChannels() {
    val channel = NotificationChannel(RING_CHANNEL, "Будильник", NotificationManager.IMPORTANCE_HIGH)
    channel.setSound(null, null)
    notifications.createNotificationChannel(channel)
    val check = NotificationChannel(CHECK_CHANNEL, "Проверка пробуждения", NotificationManager.IMPORTANCE_HIGH)
    check.enableVibration(true)
    notifications.createNotificationChannel(check)
}

fun Context.openApp(): PendingIntent = PendingIntent.getActivity(
    this,
    0,
    Intent(this, MainActivity::class.java),
    PendingIntent.FLAG_IMMUTABLE,
)

private fun Context.signal(action: String = RingService.FIRE): PendingIntent =
    PendingIntent.getForegroundService(this, 1, Intent(this, RingService::class.java).setAction(action), FLAGS)

private fun Context.checkIntent(check: WakeCheck, action: String): PendingIntent =
    PendingIntent.getBroadcast(
        this,
        check.alarm.id,
        Intent(this, Restore::class.java)
            .setAction(action).putExtra("id", check.alarm.id).putExtra("starts", check.starts),
        FLAGS,
    )

@SuppressLint("MissingPermission")
private fun Context.showCheck(check: WakeCheck) {
    if (!notifications.areNotificationsEnabled()) return
    ensureChannels()
    val challenge = check.task != null
    val action = if (challenge) Notification.Action.Builder(null, "Решить пример", openApp())
        else Notification.Action.Builder(null, "Я встал", checkIntent(check, CONFIRM))
    val notice = Notification.Builder(this, CHECK_CHANNEL)
        .setSmallIcon(R.drawable.sun)
        .setContentTitle("Ты уже проснулся?")
        .setContentText(
            if (challenge) "Реши пример за минуту, иначе будильник зазвонит снова"
                else "Подтверди, иначе будильник зазвонит снова",
        )
        .setCategory(Notification.CATEGORY_REMINDER)
        .setWhen(check.end).setUsesChronometer(true).setChronometerCountDown(true)
        .setTimeoutAfter((check.end - System.currentTimeMillis()).coerceAtLeast(1))
        .setOngoing(true).setOnlyAlertOnce(true)
        .setVisibility(Notification.VISIBILITY_PUBLIC).setContentIntent(openApp())
        .addAction(action.build())
        .build()
    notifications.notify(CHECK_CHANNEL, check.alarm.id, notice)
}

// Only the earliest audible event needs an AlarmClockInfo. Each reminder also has
// a separate exact broadcast so the 60-second confirmation window is silent apart
// from the notification. Every transition recalculates the next audible event.
fun Context.storeBook(next: Book, force: Boolean = false): Boolean {
    val old = loadBook()
    if (next != old || !prefs.contains(BOOK)) {
        persistBook(next)
    }
    // Binder calls into the launcher must not hold up alarm scheduling or input.
    if (force || next.alarms != old.alarms || next.deferred != old.deferred ||
        next.checks != old.checks || next.current?.alarm != old.current?.alarm) refreshWidgets()
    // A correct answer changes the session, not the next system alarm.
    if (!force && next.alarms == old.alarms && next.deferred == old.deferred && next.checks == old.checks)
        return true
    for (check in old.checks - next.checks.toSet()) {
        alarms.cancel(checkIntent(check, ASK))
        notifications.cancel(CHECK_CHANNEL, check.alarm.id)
    }
    val trigger = next.nextRing
    if (trigger == null && (force || old.nextRing != null)) alarms.cancel(signal())
    if (trigger == null) return true
    if (!canSchedule) return false
    return try {
        if (force || trigger != old.nextRing) {
            alarms.setAlarmClock(AlarmManager.AlarmClockInfo(trigger, openApp()), signal())
        }
        val now = System.currentTimeMillis()
        for (check in next.checks) {
            if (!force && check in old.checks) continue
            if (check.open(now)) showCheck(check)
            else if (check.starts > now) {
                // Keep the entire check window available even in deep idle.
                alarms.setAlarmClock(
                    AlarmManager.AlarmClockInfo(check.starts, openApp()),
                    checkIntent(check, ASK),
                )
            }
        }
        true
    } catch (_: SecurityException) {
        false
    }
}

class Restore : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        with(context) {
            val now = System.currentTimeMillis()
            var book = loadBook()
            when (intent.action) {
                ASK, CONFIRM -> {
                    val id = intent.getIntExtra("id", -1)
                    val starts = intent.getLongExtra("starts", 0)
                    val check = book.checks.find { it.alarm.id == id && it.starts == starts } ?: return
                    if (intent.action == CONFIRM) storeBook(book.confirm(id, starts, now))
                    else if (check.open(now)) showCheck(check)
                    return
                }
                Intent.ACTION_TIMEZONE_CHANGED -> book = book.changeZone(ZonedDateTime.now())
                Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                    book = book.stopTest()
                    if (book.current != null && canSchedule) {
                        try {
                            alarms.setAlarmClock(
                                AlarmManager.AlarmClockInfo(now + 2000, openApp()),
                                signal(RingService.RESUME),
                            )
                        } catch (_: SecurityException) { /* Checked again when the app opens. */ }
                    }
                }
            }
            storeBook(book, force = true)
        }
    }
}
