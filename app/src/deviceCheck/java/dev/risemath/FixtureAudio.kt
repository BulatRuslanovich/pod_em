package dev.risemath

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

// Exercise the real Android ContentResolver with a harmless bundled song.
class FixtureAudio : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri) = if (uri.lastPathSegment == "backup") "application/zip" else "audio/ogg"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        args: Array<out String>?,
        order: String?,
    ) =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf("Morning.ogg")) }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        if (uri.lastPathSegment == "backup") {
            require(mode == "r" || mode == "wt")
            val file = File(requireNotNull(context).cacheDir, "test-backup.zip")
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
            return AssetFileDescriptor(fd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
        }
        require(mode == "r" && uri.lastPathSegment == "piano")
        return requireNotNull(context).resources.openRawResourceFd(R.raw.piano)
    }
}
