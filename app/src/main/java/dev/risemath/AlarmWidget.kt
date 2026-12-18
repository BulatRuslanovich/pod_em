package dev.risemath

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.widget.RemoteViews
import dev.risemath.data.loadBook
import dev.risemath.domain.Book
import dev.risemath.domain.widgetInfo
import dev.risemath.ui.chosenSkin
import java.util.concurrent.Executors

const val ADD_ALARM = "dev.risemath.ADD_ALARM"

class AlarmWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        context.updateWidgets(context.loadBook())
    }
}

private val widgetWork = Executors.newSingleThreadExecutor { Thread(it, "alarm-widget") }

fun Context.refreshWidgets() {
    val app = applicationContext
    widgetWork.execute { runCatching { app.updateWidgets(app.loadBook()) } }
}

fun Context.updateWidgets(book: Book) {
    if (getSystemService(UserManager::class.java)?.isUserUnlocked != true) return
    val manager = getSystemService(AppWidgetManager::class.java) ?: return
    val ids = manager.getAppWidgetIds(ComponentName(this, AlarmWidget::class.java))
    if (ids.isEmpty()) return
    val line = book.widgetInfo()
    val add = PendingIntent.getActivity(
        this,
        2,
        Intent(this, MainActivity::class.java)
            .setAction(ADD_ALARM),
        PendingIntent.FLAG_IMMUTABLE,
    )
    val views = RemoteViews(packageName, R.layout.next_alarm).apply {
        setImageViewResource(R.id.widget_art, chosenSkin().art(line.active))
        setTextViewText(R.id.widget_label, line.label)
        setTextViewText(R.id.widget_time, line.time)
        setTextViewText(R.id.widget_detail, line.detail)
        setOnClickPendingIntent(R.id.widget_body, openApp())
        setOnClickPendingIntent(R.id.widget_new, add)
    }
    manager.updateAppWidget(ids, views)
}

fun MainActivity.pinWidget() {
    val manager = getSystemService(AppWidgetManager::class.java)
    val pinned = runCatching {
        manager != null && manager.isRequestPinAppWidgetSupported &&
            manager.requestPinAppWidget(ComponentName(this, AlarmWidget::class.java), null, null)
    }.getOrDefault(false)
    if (!pinned) toast("На рабочем столе удерживай свободное место и выбери «Виджеты» → «Подъём»")
}
