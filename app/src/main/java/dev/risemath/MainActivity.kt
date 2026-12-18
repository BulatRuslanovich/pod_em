package dev.risemath

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.risemath.audio.SoundProbe
import dev.risemath.audio.cleanSounds
import dev.risemath.audio.copyLegacySounds
import dev.risemath.data.BOOK
import dev.risemath.data.BookCodec
import dev.risemath.data.loadBook
import dev.risemath.data.localizeSounds
import dev.risemath.data.prefs
import dev.risemath.data.record
import dev.risemath.data.usedSounds
import dev.risemath.domain.Alarm
import dev.risemath.domain.Book
import dev.risemath.domain.Session
import dev.risemath.domain.WakeCheck
import dev.risemath.domain.countdown
import dev.risemath.domain.durationText
import dev.risemath.domain.localTime
import dev.risemath.domain.newAlarm
import dev.risemath.ui.AlarmList
import dev.risemath.ui.BG
import dev.risemath.ui.CARD
import dev.risemath.ui.Challenge
import dev.risemath.ui.ERROR
import dev.risemath.ui.FILL
import dev.risemath.ui.INK
import dev.risemath.ui.INSET
import dev.risemath.ui.Music
import dev.risemath.ui.MusicSelection
import dev.risemath.ui.SOFT
import dev.risemath.ui.Stack
import dev.risemath.ui.WRAP
import dev.risemath.ui.cancelTransfer
import dev.risemath.ui.dp
import dev.risemath.ui.fit
import dev.risemath.ui.label
import dev.risemath.ui.loadTheme
import dev.risemath.ui.pads
import dev.risemath.ui.pickedArchive
import dev.risemath.ui.round
import dev.risemath.ui.showCheckScreen
import dev.risemath.ui.showEditor
import dev.risemath.ui.showHistory
import dev.risemath.ui.showHome
import dev.risemath.ui.showSettings
import dev.risemath.ui.showSoundReview
import dev.risemath.ui.showTasks
import dev.risemath.ui.showTransfer
import dev.risemath.ui.showWeek
import dev.risemath.ui.tap
import java.time.LocalDate

enum class Page { HOME, EDIT, SOUND, TASKS, SETTINGS, WEEK, HISTORY, TRANSFER, SOUND_REVIEW }

private class RetainedWork(val music: MusicSelection, val transfer: Transfer)

class MainActivity : Activity() {
    var page = Page.HOME
        private set
    var selectedDay: LocalDate = LocalDate.now()
    private var returnToWeek = false
    var draft = Alarm(1)
    private var initial = draft
    private var pending: Alarm? = null
    private var testing = false
    private var sheet: Dialog? = null
    private var scroll: ScrollView? = null
    private var visibleList: ListView? = null
    private var listPage: Page? = null
    private var homeIndex = 0
    private var homeOffset = 0
    private var soundIndex = 0
    private var soundOffset = 0
    var updateHome: ((Book) -> Boolean)? = null
    private val positions = mutableMapOf<Page, Int>()
    private var shownBook: Book? = null
    private var transition = 0
    private var lastTouch = 0L
    private var lockMode: Boolean? = null
    val audio get() = getSystemService(AudioManager::class.java)!!
    val music = Music(this)
    var probe: SoundProbe? = null
    lateinit var transfer: Transfer
        private set
    private var challenge: Challenge? = null
    private var answerState: Bundle? = null
    private var practice: Session? = null
    private var practiceStarted = 0L
    var tick: ((Long) -> Unit)? = null
    private var checkShown: WakeCheck? = null
    var checkDigits = ""
    private val main = Handler(Looper.getMainLooper())
    private val refresh = Runnable {
        if (shownBook != loadBook()) render()
    }
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == BOOK) {
            main.removeCallbacks(refresh)
            main.post(refresh)
        }
    }
    private val ticker = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val book = shownBook
            if (book != null && book.current == null &&
                book.openCheck(now) != checkShown) render()
            tick?.invoke(now)
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(state: Bundle?) {
        loadTheme()
        super.onCreate(state)
        ensureChannels()
        @Suppress("DEPRECATION")
        val work = lastNonConfigurationInstance as? RetainedWork
        music.restore(work?.music)
        transfer = work?.transfer ?: Transfer(applicationContext)
        volumeControlStream = AudioManager.STREAM_ALARM
        val book = loadBook()
        if (state == null) storeBook(book, force = true)
        state?.let {
            page = Page.valueOf(it.getString("page", Page.HOME.name))
            it.getString("draft")?.let { encoded ->
                val alarms = BookCodec.decode(encoded).alarms
                draft = alarms[0]
                initial = alarms[1]
                pending = alarms.getOrNull(2)
            }
            selectedDay = LocalDate.ofEpochDay(it.getLong("selectedDay", selectedDay.toEpochDay()))
            returnToWeek = it.getBoolean("returnToWeek")
            practice = it.getString("practice")?.let { saved -> BookCodec.decode(saved).current }
            practiceStarted = it.getLong("practiceStarted")
            answerState = it.getBundle("answerState")
            checkShown = book.checks.firstOrNull { check ->
                check.alarm.id == it.getInt("checkId") && check.starts == it.getLong("checkStart") && check.task != null
            }
            if (checkShown != null) checkDigits = it.getString("checkDigits", "")
            testing = it.getBoolean("test")
            positions[page] = it.getInt("scroll")
            homeIndex = it.getInt("homeIndex")
            homeOffset = it.getInt("homeOffset")
            soundIndex = it.getInt("soundIndex")
            soundOffset = it.getInt("soundOffset")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            ) { back() }
        }
        if (state == null) {
            openShortcut(intent, book)
            if (page == Page.HOME && book.current == null) {
                maintainSounds(book)
            }
        }
        updateLockScreen(book.current != null)
    }

    private fun maintainSounds(book: Book) {
        val keys = book.usedSounds().filter { it.startsWith("content:") }
        if (keys.isEmpty()) return cleanSounds()

        copyLegacySounds(keys) { copied ->
            if (isDestroyed || isFinishing || page != Page.HOME) return@copyLegacySounds

            // Re-read after the asynchronous copy so an edit or a ring always wins.
            val current = loadBook()
            if (current.current != null) return@copyLegacySounds

            val updated = current.localizeSounds(copied)
            if (updated != current) storeBook(updated)
            if (updated.usedSounds().any { it in keys && it !in copied }) {
                toast("Нет доступа к старой мелодии. Выбери файл заново")
            }
            cleanSounds()
        }
    }

    private fun openShortcut(from: Intent, book: Book) {
        if (from.action != ADD_ALARM || book.current != null) return
        if (page != Page.HOME && page != Page.SETTINGS && page != Page.WEEK) return
        returnToWeek = false
        initial = book.newAlarm()
        draft = initial
        positions.clear()
        scroll = null
        page = Page.EDIT
    }

    override fun onSaveInstanceState(outState: Bundle) {
        rememberList()
        outState.putInt("homeIndex", homeIndex)
        outState.putInt("homeOffset", homeOffset)
        outState.putInt("soundIndex", soundIndex)
        outState.putInt("soundOffset", soundOffset)
        outState.putString("page", page.name)
        outState.putString("draft", BookCodec.encode(Book(listOfNotNull(draft, initial, pending))))
        outState.putLong("selectedDay", selectedDay.toEpochDay())
        outState.putBoolean("returnToWeek", returnToWeek)
        practice?.let {
            outState.putString("practice", BookCodec.encode(Book(sessions = listOf(it))))
            outState.putLong("practiceStarted", practiceStarted)
        }
        challenge?.let { outState.putBundle("answerState", it.saveState()) }
        checkShown?.takeIf { it.task != null }?.let {
            outState.putInt("checkId", it.alarm.id)
            outState.putLong("checkStart", it.starts)
            outState.putString("checkDigits", checkDigits)
        }
        outState.putBoolean("test", testing)
        outState.putInt("scroll", scroll?.scrollY ?: 0)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        updateLockScreen(loadBook().current != null)
        prefs.registerOnSharedPreferenceChangeListener(changes)
        transfer.listener = {
            if (page == Page.TRANSFER) {
                positions.remove(Page.TRANSFER)
                scroll = null
                render()
            }
        }
        main.postDelayed(ticker, 1000)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val book = loadBook()
        openShortcut(intent, book)
        updateLockScreen(book.current != null)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (loadBook().current != null) {
            pending = null
            resumeRing()
        } else if (pending != null) {
            val alarm = pending!!
            pending = null
            val checkAllowed = notifications.getNotificationChannel(CHECK_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
            if (hasNotifications && (testing || (canSchedule && (alarm.checkMinutes == 0 || checkAllowed)))) {
                activate(alarm, testing)
            } else toast("Нет нужного разрешения. Будильник не изменён")
        }
        render()
        music.resume()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        val active = challenge ?: return
        if (practice != null) return
        if (active.session.test) RingService.trialInteraction()
        if (!prefs.getBoolean("soften", false)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTouch >= 500) {
            lastTouch = now
            startService(Intent(this, RingService::class.java).setAction(RingService.SOFTEN))
        }
    }

    @Deprecated("Retain document operations during activity recreation")
    override fun onRetainNonConfigurationInstance(): Any = RetainedWork(music.selection, transfer)

    override fun onPause() {
        probe?.close()
        probe = null
        music.pause()
        super.onPause()
    }

    override fun onStop() {
        transfer.listener = null
        prefs.unregisterOnSharedPreferenceChangeListener(changes)
        main.removeCallbacks(refresh)
        main.removeCallbacks(ticker)
        super.onStop()
    }

    override fun onDestroy() {
        challenge?.close()
        sheet?.dismiss()
        music.unbind()
        if (!isChangingConfigurations) {
            music.leave()
            transfer.clear()
        }
        super.onDestroy()
    }

    fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun updateLockScreen(ringing: Boolean) {
        if (lockMode == ringing) return
        lockMode = ringing
        setShowWhenLocked(ringing)
        setTurnScreenOn(ringing)
        if (ringing) {
            sheet?.dismiss()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun resumeRing() {
        startForegroundService(Intent(this, RingService::class.java).setAction(RingService.RESUME))
    }

    // Practice never goes into the persistent alarm queue and does not start
    // the playback service. A real alarm or a wake check always takes priority.
    fun startPractice() {
        val book = loadBook()
        if (book.current != null || book.checks.any { it.open(System.currentTimeMillis()) }) return render()
        practice = Session(draft, test = true)
        practiceStarted = SystemClock.elapsedRealtime()
        render()
    }

    fun practiceAnswer(step: Session, input: String): Boolean {
        if (practice != step) return true
        if (!step.task.accepts(input)) return false
        practice = step.advance()
        if (practice == null) {
            val elapsed = countdown(SystemClock.elapsedRealtime() - practiceStarted)
            toast("Тренировка пройдена за $elapsed")
        }
        render()
        return true
    }

    fun stopPractice() {
        practice = null
        render()
    }

    fun finishStep(book: Book, message: String? = null): Boolean {
        val old = loadBook()
        val scheduled = storeBook(book)
        if (!scheduled && book.deferred != old.deferred) {
            storeBook(old, force = true)
            toast("Не удалось отложить звонок. Реши задания, чтобы его выключить")
            return false
        }
        old.current?.takeIf { !it.test && book.current?.alarm?.id != it.alarm.id }?.let { step ->
            val later = book.deferred != old.deferred
            record { it.finish(step, later, System.currentTimeMillis(), SystemClock.elapsedRealtime()) }
        }
        if (book.current == null) stopService(Intent(this, RingService::class.java))
        else if (book.current?.alarm != old.current?.alarm || book.current?.test != old.current?.test)
            resumeRing()
        render()
        if (!scheduled) toast("Проверь разрешение на точные будильники")
        else message?.let { toast(it) }
        return true
    }

    fun edit(alarm: Alarm) {
        if (page != Page.EDIT) returnToWeek = page == Page.WEEK
        // Manually saving a quick timer turns it into a regular editable alarm.
        initial = if (alarm.quickMinutes == 0) alarm else alarm.copy(quickMinutes = 0)
        draft = initial
        positions.clear()
        go(Page.EDIT)
    }

    fun closeEditor(saved: Alarm? = null) {
        val week = returnToWeek && page == Page.EDIT
        returnToWeek = false
        if (week && saved != null) {
            val first = localTime(saved.at).toLocalDate()
            val today = LocalDate.now()
            if (first in today..today.plusDays(6) &&
                (selectedDay < first || saved.days == 0 || saved.days and (1 shl (selectedDay.dayOfWeek.value - 1)) == 0))
                selectedDay = first
        }
        go(if (week) Page.WEEK else Page.HOME)
    }

    fun showSelectedSound() {
        if (page != Page.SOUND) return
        soundIndex = 0
        soundOffset = 0
        // A picker result can be followed by onResume before ListView relayout.
        // Do not save the previous row over the requested top position.
        listPage = null
        visibleList?.setSelectionFromTop(0, 0)
    }

    fun go(to: Page) {
        music.leave()
        val settingsChild = page == Page.HISTORY || page == Page.TRANSFER
        val leavingTransfer = page == Page.TRANSFER && to != page
        if (to == Page.SOUND) {
            soundIndex = 0
            soundOffset = 0
        }
        scroll?.let { positions[page] = it.scrollY }
        if (to == Page.HOME || to == Page.WEEK) {
            positions.clear()
            if (page == Page.EDIT || page == Page.HOME && to == Page.HOME) music.releaseUnusedFiles()
        }
        else if (to != Page.EDIT && !(settingsChild && to == Page.SETTINGS)) positions.remove(to)
        scroll = null
        transition = if (to == Page.HOME || (to == Page.WEEK && page == Page.EDIT) || settingsChild ||
            (to == Page.EDIT && (page == Page.SOUND || page == Page.TASKS || page == Page.SOUND_REVIEW))) -1 else 1
        page = to
        if (leavingTransfer) transfer.clear()
        render()
    }

    @Deprecated("Compatibility with Android 8–12")
    override fun onBackPressed() = back()

    fun back() {
        val book = loadBook()
        when {
            book.current?.test == true -> finishStep(book.stopTest())
            book.current != null -> moveTaskToBack(true)
            checkShown != null -> moveTaskToBack(true)
            practice != null -> stopPractice()
            page == Page.HOME -> finish()
            page == Page.EDIT && draft.copy(durationMs = initial.durationMs) != initial ->
                confirm(
                    "Выйти без сохранения?",
                    "Изменения будильника будут потеряны.",
                    "Выйти",
                ) { closeEditor() }
            page == Page.EDIT -> closeEditor()
            page == Page.SOUND && music.job != null ->
                confirm("Отменить загрузку?", "Останется прежняя мелодия.", "Прервать") { go(Page.EDIT) }
            page == Page.SOUND || page == Page.TASKS || page == Page.SOUND_REVIEW -> go(Page.EDIT)
            page == Page.TRANSFER && transfer.busy -> cancelTransfer()
            page == Page.HISTORY || page == Page.TRANSFER -> go(Page.SETTINGS)
            else -> go(Page.HOME)
        }
    }

    private fun rememberList() {
        val list = visibleList ?: return
        val top = list.getChildAt(0) ?: return
        val index = list.firstVisiblePosition.coerceAtLeast(0)
        when (listPage) {
            Page.HOME -> {
                homeIndex = index
                homeOffset = top.top
            }
            Page.SOUND -> {
                soundIndex = index
                soundOffset = top.top
            }
            else -> Unit
        }
    }

    fun render() {
        if (isFinishing || isDestroyed) return
        val book = loadBook()
        shownBook = book
        val current = book.current
        val now = System.currentTimeMillis()
        val open = if (current == null) book.openCheck(now) else null
        if (checkShown != open) checkDigits = ""
        checkShown = open
        if (current != null || checkShown != null) practice = null
        val session = current ?: practice
        val saved = answerState
        answerState = null
        updateLockScreen(current != null)
        if (session != null && challenge?.silent == (practice != null) && challenge?.display(session) == true) return
        if (session == null && checkShown == null && page == Page.HOME && updateHome?.invoke(book) == true) {
            transition = 0
            return
        }
        rememberList()
        visibleList = null
        listPage = null
        updateHome = null
        challenge?.close()
        challenge = null
        probe?.close()
        probe = null
        music.unbind()
        tick = null
        scroll?.let { positions[page] = it.scrollY }
        val check = checkShown
        when {
            session != null -> {
                music.leave()
                challenge = Challenge(this, session, practice != null, saved).also { it.show() }
            }
            check != null -> {
                sheet?.dismiss()
                music.leave()
                showCheckScreen(check)
            }
            page == Page.HOME -> showHome(book)
            page == Page.EDIT -> showEditor(book)
            page == Page.SOUND -> music.screen()
            page == Page.TASKS -> showTasks()
            page == Page.SETTINGS -> showSettings()
            page == Page.WEEK -> showWeek(book)
            page == Page.HISTORY -> showHistory()
            page == Page.TRANSFER -> showTransfer(book)
            page == Page.SOUND_REVIEW -> showSoundReview()
        }
        tick?.invoke(now)
    }

    fun screen(
        header: (Stack.() -> Unit)? = null,
        footer: (Stack.() -> Unit)? = null,
        centered: Boolean = false,
        items: BaseAdapter? = null,
        onList: ((ListView) -> Unit)? = null,
        content: Stack.() -> Unit,
    ) {
        val side = maxOf(dp(18), (resources.displayMetrics.widthPixels - dp(476)) / 2)
        val root = Stack(this).apply {
            setBackgroundColor(BG)
            setPadding(side, 0, side, 0)
            if (Build.VERSION.SDK_INT >= 35) setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(side + bars.left, bars.top, side + bars.right, bars.bottom)
                insets
            }
        }
        val compact = centered && resources.configuration.screenHeightDp < 705
        if (header != null) root.row(h = if (compact) 54 else 70, body = header)
        val body = Stack(this).apply {
            if (centered) gravity = Gravity.CENTER_VERTICAL
            content()
            if (!centered && items == null) gap(14)
        }
        val overlay = checkShown != null || practice != null || shownBook?.current != null
        if (items == null) {
            val container = ScrollView(this).apply {
                isFillViewport = true
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(body, FILL, WRAP)
            }
            root.put(container, FILL, 0, 1f)
            scroll = if (overlay) null else container
            val pos = if (overlay) 0 else positions[page] ?: 0
            if (pos > 0) container.post { container.scrollTo(0, pos) }
        } else {
            scroll = null
            val list = ListView(this).apply {
                divider = null
                dividerHeight = 0
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                selector = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
                addHeaderView(body, null, false)
                adapter = items
                itemsCanFocus = true
                if (page == Page.HOME && (homeIndex > 0 || homeOffset != 0))
                    setSelectionFromTop(homeIndex.coerceIn(0, items.count), homeOffset)
                if (page == Page.SOUND && (soundIndex > 0 || soundOffset != 0))
                    setSelectionFromTop(soundIndex.coerceIn(0, items.count), soundOffset)
            }
            if (items is AlarmList) items.list = list
            visibleList = list
            listPage = page
            onList?.invoke(list)
            root.put(list, FILL, 0, 1f)
        }
        if (footer != null) {
            root.gap(if (compact) 6 else 10)
            root.row(body = footer)
            root.gap(if (compact) 8 else 14)
        }
        setContentView(root)
        if (transition != 0 && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            root.translationX = transition * dp(18).toFloat()
            root.animate().translationX(0f).setDuration(150).start()
        }
        transition = 0
    }

    fun bar(title: String, extra: (Stack.() -> Unit)? = null): Stack.() -> Unit = {
        iconButton(R.drawable.ic_back, "Назад", bg = CARD) { back() }
        text(title, 19, INK, true, 0, 46, 1f, true).fit(14, 19)
        if (extra != null) extra() else gap(46)
    }

    fun dialog(dialog: Dialog) {
        sheet?.dismiss()
        sheet = dialog
        dialog.show()
    }

    fun confirm(title: String, detail: String, action: String, onYes: () -> Unit) {
        dialog(
            AlertDialog.Builder(this).setTitle(title).setMessage(detail)
                .setNegativeButton("Отмена", null).setPositiveButton(action) { _, _ -> onYes() }.create(),
        )
    }

    fun options(title: String, items: List<Pair<String, () -> Unit>>) {
        choiceSheet(title, items.size, { items[it].first }) { items[it].second() }
    }

    // Keep the title and Cancel action on screen. Large collections (such as
    // imported templates) only build labels and Android views for visible rows.
    fun choiceSheet(title: String, itemCount: Int, label: (Int) -> String, choose: (Int) -> Unit): Dialog {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val available = (resources.configuration.screenHeightDp - 206).coerceIn(54, 432)

        fun select(index: Int) {
            d.dismiss()
            choose(index)
        }

        fun color(value: String) = if (value.startsWith("Удалить")) ERROR else INK

        val list = Stack(this).apply {
            round(CARD, 26)
            pads(18, 14)
            text(title, 20, INK, true, h = 50, center = true).fit(13, 20)
            if (itemCount * 54 <= available) {
                repeat(itemCount) { index ->
                    val value = label(index)
                    text(value, 17, color(value), h = 54, center = true).apply {
                        fit(12, 17)
                        tap { select(index) }
                    }
                }
            } else {
                val choices = put(ListView(context), FILL, available)
                choices.divider = null
                choices.dividerHeight = 0
                choices.adapter = object : BaseAdapter() {
                    override fun getCount() = itemCount

                    override fun getItem(position: Int) = label(position)

                    override fun getItemId(position: Int) = position.toLong()

                    override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
                        val row = convert as? TextView ?: TextView(parent.context).apply {
                            layoutParams = AbsListView.LayoutParams(FILL, dp(54))
                            gravity = Gravity.CENTER
                            includeFontPadding = false
                            fit(12, 17)
                        }
                        val value = getItem(position)
                        row.label(value)
                        row.setTextColor(color(value))
                        return row
                    }
                }
                choices.setOnItemClickListener { _, _, index, _ -> select(index) }
            }
            gap(8)
            button("Отмена", fill = INSET, ink = SOFT) { d.dismiss() }
        }
        d.setContentView(list)
        d.window?.apply {
            setGravity(Gravity.BOTTOM)
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(0.65f)
        }
        dialog(d)
        d.window?.setLayout(minOf(resources.displayMetrics.widthPixels - dp(20), dp(480)), WRAP)
        return d
    }

    fun settings(action: String = Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
        val uri = Uri.parse("package:$packageName")
        try {
            startActivity(Intent(action, uri))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
        }
    }

    fun notificationSettings(id: String) {
        if (!notifications.areNotificationsEnabled()) return settings()
        try {
            startActivity(
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, id),
            )
        } catch (_: ActivityNotFoundException) { settings() }
    }

    fun activate(alarm: Alarm, test: Boolean = false) {
        val book = loadBook()
        if (book.current != null) return render()
        if (!test && alarm.date != null && !alarm.enable().enabled) {
            pending = null
            toast("Это время уже прошло. Выбери более позднее время или другую дату")
            if (page != Page.EDIT) edit(alarm)
            return
        }
        pending = alarm
        testing = test
        when {
            Build.VERSION.SDK_INT >= 33 && !notifications.areNotificationsEnabled() &&
                !prefs.getBoolean("asked", false) -> {
                prefs.edit().putBoolean("asked", true).apply()
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 55)
            }
            !hasNotifications -> {
                toast("Разреши уведомления с высокой важностью")
                notificationSettings(RING_CHANNEL)
            }
            !test && !canSchedule -> settings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            !test && alarm.checkMinutes > 0 &&
                notifications.getNotificationChannel(CHECK_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE -> {
                toast("Разреши уведомления для проверки пробуждения")
                notificationSettings(CHECK_CHANNEL)
            }
            test -> {
                pending = null
                music.stop()
                startForegroundService(
                    Intent(this, RingService::class.java).setAction(RingService.TEST)
                        .putExtra("draft", BookCodec.encode(Book(listOf(alarm)))),
                )
            }
            else -> {
                pending = null
                val updated = alarm.edited(book.alarms.find { it.id == alarm.id })
                if (!updated.enabled) {
                    toast("Выбери другое время или дату")
                    return
                }
                if (storeBook(book.save(updated))) {
                    val delay = durationText(updated.at - System.currentTimeMillis())
                    toast(
                        if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == 0)
                            "Звонок через $delay. Громкость будильника на нуле" else "Звонок через $delay",
                    )
                    if (page == Page.HOME || updated.lockTrial) render() else {
                        if (book.alarms.none { it.id == updated.id }) {
                            homeIndex = 0
                            homeOffset = 0
                        }
                        closeEditor(updated)
                    }
                } else {
                    storeBook(book)
                    toast("Не удалось поставить будильник. Проверь разрешения")
                    render()
                }
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 55) return
        val alarm = pending
        pending = null
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED && alarm != null)
            activate(alarm, testing)
        else {
            toast("Чтобы поставить будильник, разреши уведомления")
            render()
        }
    }

    @Deprecated("Platform document and ringtone pickers")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (page == Page.TRANSFER) pickedArchive(requestCode, data.data)
        else music.picked(requestCode, data)
    }
}
