package dev.risemath.audio

import android.content.Context
import android.media.AudioManager

fun Context.systemAlarmPercent(): Int = runCatching {
    val audio = getSystemService(AudioManager::class.java)!!
    val n = audio.getStreamVolume(AudioManager.STREAM_ALARM)
    if (n == 0 || audio.isStreamMute(AudioManager.STREAM_ALARM)) 0 else
        (100 * n / audio.getStreamMaxVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)).coerceIn(1, 100)
}.getOrDefault(-1)
