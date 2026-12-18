package dev.risemath

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.risemath.audio.AlarmOutput
import dev.risemath.audio.alarmPlayer
import dev.risemath.audio.systemAlarmPercent
import dev.risemath.data.BookCodec
import dev.risemath.data.loadBook
import dev.risemath.data.prefs
import dev.risemath.data.record
import dev.risemath.domain.Alarm
import dev.risemath.domain.MAX_LATENESS
import dev.risemath.domain.OutputState
import dev.risemath.domain.TRIAL_IDLE

class RingService : Service() {
    companion object {
        const val FIRE = "dev.risemath.FIRE"
        const val TEST = "dev.risemath.TEST"
        const val RESUME = "dev.risemath.RESUME"
        const val SOFTEN = "dev.risemath.SOFTEN"
        private const val STOP_TRIAL = "dev.risemath.STOP_TRIAL"
        private var lastTrialAction = 0L

        fun trialInteraction() {
            if (output?.test == true) lastTrialAction = SystemClock.elapsedRealtime()
        }

        // Read and written only on the main looper. No track names go to logs.
        var output: AlarmOutput? = null
            private set
    }

    private val player by lazy { alarmPlayer(this) }
    private var playing: Alarm? = null
    private var testing = false
    private var vibrator: Vibrator? = null
    private val main = Handler(Looper.getMainLooper())
    private var lastStart = 0
    private val idle = object : Runnable {
        override fun run() {
            if (!testing) return
            val book = loadBook()
            if (book.current?.test != true) return
            val elapsed = SystemClock.elapsedRealtime() - lastTrialAction
            val updated = book.stopIdleTest(elapsed)
            if (updated != book) {
                storeBook(updated)
                stopSelf(lastStart)
            } else main.postDelayed(this, TRIAL_IDLE - elapsed)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        if (intent?.action == SOFTEN && playing != null) {
            player.soften()
            return START_STICKY
        }
        val old = loadBook()
        val now = System.currentTimeMillis()
        val book = when (intent?.action) {
            FIRE -> old.due(now)
            STOP_TRIAL -> old.stopTest()
            TEST -> {
                val draft = intent.getStringExtra("draft")?.let { BookCodec.decode(it).alarms.first() }
                if (draft != null) old.test(draft) else old
            }
            else -> old
        }
        if (book != old || intent?.action == FIRE) storeBook(book, force = intent?.action == FIRE)
        if (intent?.action == FIRE && old.nextRing?.let { now - it > MAX_LATENESS } == true)
            record { it.missed(old, now) }
        val session = book.current
        if (session == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val alarm = session.alarm
        if (alarm == playing && session.test == testing) return START_STICKY
        ensureChannels()
        val open = openApp()
        val notice = Notification.Builder(this, RING_CHANNEL)
            .setSmallIcon(R.drawable.sun)
            .setContentTitle(if (session.test) "Пробный звонок" else alarm.title.ifBlank { "Пора вставать!" })
            .setContentText(
                if (session.test) "Проба завершится через 2 минуты без действий"
                    else "Выполни задания, чтобы выключить сигнал",
            )
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open)
        if (Build.VERSION.SDK_INT >= 31) {
            notice.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        main.removeCallbacks(idle)
        if (session.test) {
            val stop = PendingIntent.getService(
                this,
                24,
                Intent(this, RingService::class.java).setAction(STOP_TRIAL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
            )
            notice.addAction(Notification.Action.Builder(null, "Завершить пробу", stop).build())
            lastTrialAction = SystemClock.elapsedRealtime()
            main.postDelayed(idle, TRIAL_IDLE)
        } else notice.setFullScreenIntent(open, true)
        startForeground(23, notice.build())
        playing = alarm
        testing = session.test
        val report = AlarmOutput(alarm, testing)
        output = report
        val elapsed = SystemClock.elapsedRealtime()
        vibrator?.cancel()
        if (alarm.vibrate) vibrate()
        player.start(
            alarm,
            onStarted = { actual ->
                val started = report.started(actual)
                output = started
                if (!session.test) record { it.sound(session, started.state, systemAlarmPercent()) }
                if (actual != alarm.sound) prefs.edit().putString("failed_audio", alarm.sound).apply()
                else if (prefs.getString("failed_audio", null) == actual)
                    prefs.edit().remove("failed_audio").apply()
            },
            onFailure = {
                output = report.copy(state = OutputState.FAILED)
                if (!session.test) record { it.sound(session, OutputState.FAILED, systemAlarmPercent()) }
                prefs.edit().putString("failed_audio", alarm.sound).apply()
                vibrate()
            },
        )
        if (!session.test) record { it.start(session, now, elapsed) }
        return START_STICKY
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val device = if (Build.VERSION.SDK_INT >= 31)
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        else getSystemService(Vibrator::class.java)
        vibrator = device
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 450, 350, 450, 1100), 0)
        if (Build.VERSION.SDK_INT >= 33)
            device?.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        else device?.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
    }

    override fun onDestroy() {
        main.removeCallbacks(idle)
        output = null
        player.stop()
        vibrator?.cancel()
        super.onDestroy()
    }
}
