package dev.risemath.data

import android.content.Context
import android.content.SharedPreferences
import dev.risemath.domain.Book

const val BOOK = "book"

// SharedPreferences caches writes in-process. Use the same handle across
// screens and decode the immutable book only once per revision.
private object Storage {
    @Volatile var preferences: SharedPreferences? = null
    @Volatile var saved: Pair<String, Book>? = null
}

val Context.deviceStorage: Context
    get() = applicationContext.createDeviceProtectedStorageContext()
val Context.prefs: SharedPreferences
    get() = Storage.preferences ?: deviceStorage.getSharedPreferences("alarm", Context.MODE_PRIVATE)
        .also { Storage.preferences = it }

fun Context.loadBook(): Book {
    val data = prefs.getString(BOOK, null) ?: return migrateLegacy(prefs.all)
    val existing = Storage.saved
    if (existing != null && existing.first == data) return existing.second
    return BookCodec.decode(data).also { Storage.saved = data to it }
}

internal fun Context.persistBook(next: Book) {
    val encoded = BookCodec.encode(next)
    Storage.saved = encoded to next
    prefs.edit().putString(BOOK, encoded).apply()
}
