package dev.risemath.data

import android.content.Context
import dev.risemath.domain.Journal

private const val LOG_ENABLED = "journal-enabled"
private const val LOG_ROWS = "journal-1"

val Context.journalEnabled get() = prefs.getBoolean(LOG_ENABLED, false)

// The service and activity update this small optional history on the same
// looper. SharedPreferences.apply queues the disk write. Turning off logging
// removes the rows and the in-memory copy in one operation.
private var cached: Journal? = null

internal fun Context.journal(): Journal {
    if (!journalEnabled) return Journal()
    return cached ?: Journal.decode(prefs.getString(LOG_ROWS, null)).also { cached = it }
}

fun Context.resetJournal(enabled: Boolean) {
    cached = null
    prefs.edit().putBoolean(LOG_ENABLED, enabled).remove(LOG_ROWS).apply()
}

fun Context.record(change: (Journal) -> Journal) {
    if (!journalEnabled) return
    val current = journal()
    val next = change(current)
    if (next != current) {
        cached = next
        prefs.edit().putString(LOG_ROWS, next.encode()).apply()
    }
}
