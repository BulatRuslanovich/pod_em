package dev.risemath.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import dev.risemath.MainActivity
import dev.risemath.Page
import dev.risemath.R
import dev.risemath.audio.Tone
import dev.risemath.audio.TrackImport
import dev.risemath.audio.WAVE_LIMIT_MS
import dev.risemath.audio.WaveRequest
import dev.risemath.audio.Waveform
import dev.risemath.audio.alarmPlayer
import dev.risemath.audio.cleanSounds
import dev.risemath.audio.readDuration
import dev.risemath.audio.tones
import dev.risemath.data.NoTrackSpace
import dev.risemath.data.isPickedSound
import dev.risemath.data.isTrack
import dev.risemath.data.loadBook
import dev.risemath.domain.audioTime
import dev.risemath.domain.maxStartSecond

// Draft-only choices can outlive a configuration change but never refer to
// the old Activity. No waveforms, temporary titles or seek history go on disk.
class MusicSelection {
    val imported = linkedMapOf<String, Tone>()
    val durations = mutableMapOf<String, Int>()
    val offsets = mutableMapOf<String, Int>()
    val waves = linkedMapOf<String, Waveform>()
    var job: TrackImport? = null
    var request: WaveRequest? = null
    var failedScan: String? = null
}

class Music(private val host: MainActivity) {
    private val player by lazy { alarmPlayer(host) }
    private var playing: String? = null
    private var ready = false
    private var error: String? = null
    private var muted = false
    private var visible = false
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stop() }
    private val bindings = mutableListOf<() -> Unit>()
    var selection = MusicSelection()
        private set
    private val imported get() = selection.imported
    private val durations get() = selection.durations
    private val offsets get() = selection.offsets
    private val inspected = mutableSetOf<String>()
    var job: TrackImport?
        get() = selection.job
        private set(value) { selection.job = value }

    fun unbind() {
        bindings.clear()
    }

    fun resume() {
        visible = true
        if (host.page == Page.SOUND && host.loadBook().current == null) {
            job?.listen(::imported)
            selection.request?.let(::observeWave)
        }
    }

    fun pause() {
        visible = false
        job?.listen(null)
        selection.request?.listen(null)
        stop()
    }

    fun restore(previous: MusicSelection?) {
        if (previous != null) selection = previous
    }

    private fun cancelWave() {
        selection.request?.cancel()
        selection.request = null
        selection.failedScan = null
    }

    private fun observeWave(request: WaveRequest) {
        request.listen {
            if (request === selection.request && request.key == host.draft.sound) {
                request.result?.let { result ->
                    request.listen(null)
                    selection.request = null
                    result.onSuccess { wave ->
                        val cache = selection.waves
                        if (cache.size >= 6) cache.remove(cache.keys.first())
                        cache[request.key] = wave
                    }.onFailure { selection.failedScan = request.key }
                }
                update()
            }
        }
    }

    private fun scanOrCancel() {
        val running = selection.request != null
        cancelWave()
        val key = host.draft.sound
        if (running || !visible || job != null || !key.isTrack() || duration() < 5000) return update()
        val request = WaveRequest(host.applicationContext, key, duration())
        selection.request = request
        observeWave(request)
    }

    fun leave() {
        cancelWave()
        job?.cancel()
        job = null
        unbind()
        stop()
        error = null
    }

    fun releaseUnusedFiles() {
        selection = MusicSelection()
        inspected.clear()
        host.cleanSounds()
    }

    private fun update() = bindings.forEach { it() }

    fun stop(refresh: Boolean = true) {
        handler.removeCallbacks(timeout)
        if (playing == null) return
        player.stop()
        playing = null
        ready = false
        if (refresh) update()
    }

    private fun isMuted() = host.audio.getStreamVolume(AudioManager.STREAM_ALARM) == 0

    private fun duration() = durations[host.draft.sound] ?: host.draft.durationMs

    private fun inspectDuration() {
        val key = host.draft.sound
        if (!key.isTrack() || duration() > 0 || !inspected.add(key)) return
        host.readDuration(key) { ms ->
            if (!host.isDestroyed && key in inspected) {
                durations[key] = ms
                if (host.draft.sound == key) update()
            }
        }
    }

    private fun applyTone(tone: Tone) {
        val old = host.draft
        if (tone.key != old.sound) cancelWave()
        if (old.sound.isTrack()) offsets[old.sound] = old.startSecond
        val start = offsets[tone.key] ?: 0
        val duration = durations[tone.key] ?: tone.durationMs
        host.draft = old.copy(
            sound = tone.key,
            soundName = tone.label,
            startSecond = start,
            durationMs = duration,
        )
        inspectDuration()
    }

    // Both the title and the play icon select exactly the sound being previewed.
    private fun select(tone: Tone) {
        if (job != null) {
            host.toast("Дождись загрузки или отмени её")
            return
        }
        val wasPlaying = playing == tone.key
        stop(refresh = false)
        applyTone(tone)
        error = null
        muted = isMuted()
        if (muted) {
            host.toast("Громкость будильника на нуле. Нажми кнопку громкости телефона")
            showVolume()
        } else if (!wasPlaying && visible && host.loadBook().current == null) {
            playing = tone.key
            player.start(
                host.draft,
                preview = true,
                onStarted = {
                    ready = true
                    update()
                    handler.postDelayed(timeout, 12_000)
                },
                onFailure = {
                    error = tone.key
                    stop()
                    host.toast("Не удалось воспроизвести. Выбери другую мелодию")
                },
            )
        }
        update()
    }

    private fun showVolume() {
        runCatching { host.audio.adjustStreamVolume(
            AudioManager.STREAM_ALARM,
            AudioManager.ADJUST_SAME,
            AudioManager.FLAG_SHOW_UI,
        ) }
    }

    @Suppress("DEPRECATION")
    private fun choose(file: Boolean) {
        if (job != null) {
            host.toast("Подожди, идёт проверка мелодии")
            return
        }
        cancelWave()
        stop()
        val intent = if (file) Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Мелодия будильника")
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            val chosen = host.draft.sound
            putExtra(
                RingtoneManager.EXTRA_RINGTONE_EXISTING_URI,
                if (chosen.startsWith("content:"))
                    Uri.parse(chosen) else RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            )
        }
        try {
            host.startActivityForResult(intent, if (file) 41 else 42)
        } catch (_: ActivityNotFoundException) {
            host.toast(if (file) "Нет приложения для выбора файла" else "Попробуй выбрать аудиофайл")
        } catch (_: SecurityException) {
            host.toast("Система не разрешила открыть выбор мелодии")
        }
    }

    @Suppress("DEPRECATION")
    fun picked(code: Int, result: Intent) {
        if ((code != 41 && code != 42) || host.page != Page.SOUND) return
        val uri = if (code == 41) result.data
        else if (Build.VERSION.SDK_INT >= 33)
            result.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        else result.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        if (uri == null || uri.scheme != "content" || uri.toString().length > 4096) {
            host.toast("Выбери другую мелодию")
            return
        }
        host.showSelectedSound()
        if (RingtoneManager.isDefault(uri)) {
            val tone = tones.first()
            applyTone(tone)
            handler.post { if (visible && host.page == Page.SOUND) select(tone) }
            return
        }
        job?.cancel()
        job = TrackImport(host.applicationContext, uri, code == 41)
        if (visible) resume()
        update()
    }

    private fun imported(result: Result<Tone>) {
        job?.listen(null)
        job = null
        result.fold(
            onSuccess = { tone ->
                imported[tone.key] = tone
                select(tone)
                // A new document adds a row. Ordinary playback never replaces the layout.
                host.render()
            },
            onFailure = { cause ->
                update()
                host.toast(
                    when (cause) {
                        is NoTrackSpace -> "Недостаточно места для копии мелодии"
                        is SecurityException -> "Нет доступа. Выбери аудиофайл из памяти телефона"
                        else -> "Не удалось открыть аудио. Прежняя мелодия сохранена"
                    },
                )
            },
        )
    }

    private fun currentTone() = Tone(
        host.draft.sound,
        host.draft.soundName,
        if (host.draft.sound.isTrack()) "Сохранена в приложении" else "Выбранная мелодия",
        durationMs = duration(),
    )

    private fun toneRow(box: Stack, tone: () -> Tone): () -> Unit = with(box) {
        lateinit var refresh: () -> Unit
        row {
            minimumHeight = context.dp(66)
            val play = iconButton(R.drawable.ic_play, "Выбрать и послушать", SECONDARY, TINT, 18) { select(tone()) }
            gap(13)
            lateinit var name: TextView
            lateinit var status: TextView
            column(0, WRAP, 1f) {
                pads(0, 9)
                name = text("", 16, INK, true).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                gap(3)
                status = text("", 13, SOFT)
            }
            gap(8)
            val check = icon(R.drawable.ic_check, BG, 16, 25).apply { round(ACCENT, 14) }
            tap { select(tone()) }
            var wasSelected: Boolean? = null
            var wasListening: Boolean? = null
            refresh = {
                val value = tone()
                val selected = host.draft.sound == value.key
                val listening = playing == value.key
                if (wasSelected != selected || wasListening != listening) {
                    isSelected = selected
                    check.visibility = if (selected) View.VISIBLE else View.INVISIBLE
                    name.setTextColor(if (selected) ACCENT else INK)
                    play.setImageResource(if (listening) R.drawable.ic_stop else R.drawable.ic_play)
                    play.setColorFilter(if (listening) BG else SECONDARY)
                    play.round(if (listening) SECONDARY else TINT, 23)
                    wasSelected = selected
                    wasListening = listening
                }
                play.contentDescription = if (listening) "Остановить" else "Выбрать и послушать ${value.label}"
                name.label(value.label)
                status.label(
                    when {
                        error == value.key -> "Не удалось воспроизвести"
                        selected && muted -> "Громкость на нуле"
                        listening && ready -> "Воспроизводится"
                        listening -> "Подготовка…"
                        else -> value.hint
                    },
                )
                status.setTextColor(if (error == value.key || (selected && muted)) ERROR else SOFT)
            }
        }
        refresh
    }

    // The selected sound and controls live in the header. Only visible songs
    // need views or playback updates, even with hundreds of saved tracks.
    private inner class SongCell(first: Tone) {
        var item = first
        lateinit var refresh: () -> Unit
        val view = Stack(host).apply {
            tag = this@SongCell
            card { refresh = toneRow(this) { item } }
            gap(8)
        }
    }

    private inner class Songs(files: List<Tone>) : BaseAdapter() {
        private val entries = files + listOf(null) + tones

        override fun getCount() = entries.size

        override fun getItem(position: Int) = entries[position]

        override fun getItemId(position: Int) = position.toLong()

        override fun getViewTypeCount() = 2

        override fun getItemViewType(position: Int) = if (getItem(position) == null) 1 else 0

        override fun areAllItemsEnabled() = false

        override fun isEnabled(position: Int) = getItem(position) != null

        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val item = getItem(position) ?: return convert ?: Stack(host).apply { title("Доступные мелодии") }
            val cell = convert?.tag as? SongCell ?: SongCell(item)
            cell.item = item
            cell.refresh()
            return cell.view
        }

        fun updateVisible(list: ListView) {
            for (i in 0 until list.childCount) {
                val cell = list.getChildAt(i)?.tag as? SongCell ?: continue
                cell.refresh()
            }
        }
    }

    fun screen() = with(host) {
        unbind()
        muted = isMuted()
        inspectDuration()
        val files = (imported.values + (listOf(draft) + loadBook().alarms)
            .filter { it.sound.isPickedSound() }.map { Tone(
                it.sound,
                it.soundName,
                if (it.sound.isTrack()) "В приложении" else "С телефона",
                durationMs = it.durationMs,
            ) }).distinctBy { it.key }
        val songs = Songs(files)
        lateinit var list: ListView
        screen(
            items = songs,
            onList = {
                list = it
                bindings += { songs.updateVisible(list) }
            },
            header = bar("Мелодия") {
                iconButton(R.drawable.ic_dots, "Разделы мелодий", bg = CARD) {
                    options(
                        "Перейти к разделу",
                        buildList {
                            add("Выбор и громкость" to { list.setSelectionFromTop(0, 0) })
                            if (files.isNotEmpty()) add("Мои мелодии" to { list.setSelectionFromTop(1, 0) })
                            add("Доступные мелодии" to { list.setSelectionFromTop(files.size + 1, 0) })
                        },
                    )
                }
            },
            footer = {
                val done = button("Готово", R.drawable.ic_check, w = FILL) {
                    if (job == null) back() else toast("Дождись проверки файла или отмени её")
                }
                bindings += { done.alpha = if (job == null) 1f else 0.55f }
            },
        ) {
            gap(6)
            card {
                this@Music.bindings += toneRow(this, ::currentTone)
                val importing = text("Проверяю файл…    Отменить", 15, ACCENT, true, h = 50, center = true)
                importing.tap {
                    job?.cancel()
                    job = null
                    update()
                }
                bindings += { importing.visibility = if (job == null) View.GONE else View.VISIBLE }
            }
            chooseStart(this)
            gap(12)
            controls(this)
            title("С телефона")
            card {
                option(R.drawable.ic_folder, "Выбрать аудиофайл", color = ACCENT) { choose(true) }
                line(49)
                option(R.drawable.ic_bell, "Мелодии Android") { choose(false) }
            }
            gap(12)
            text(
                "Нажми на трек, чтобы выбрать и послушать. Если копия файла станет недоступна, прозвучит «Сигнал».",
                14,
                SOFT,
            )
            if (files.isNotEmpty()) title("Мои мелодии")
        }
        update()
        tick = {
            val nowMuted = isMuted()
            if (muted != nowMuted) {
                muted = nowMuted
                update()
            }
        }
    }

    private fun chooseStart(box: Stack) = with(host) {
        lateinit var stamp: TextView
        lateinit var total: TextView
        lateinit var slider: SeekBar
        lateinit var graph: WaveView
        lateinit var scan: TextView
        lateinit var help: TextView
        lateinit var suggestion: TextView
        lateinit var previous: TextView
        lateinit var next: TextView
        lateinit var reset: TextView

        fun seek(position: Int) {
            if (job != null || !draft.sound.isTrack()) return
            stop(refresh = false)
            val limit = maxStartSecond(duration())
            draft = draft.copy(startSecond = position.coerceIn(0, limit), durationMs = duration())
            select(currentTone())
        }

        fun marker(n: Int) {
            stamp.label(audioTime(n))
            if (!slider.isPressed && slider.progress != n) slider.progress = n
            previous.isEnabled = n > 0
            next.isEnabled = n < slider.max
            reset.isEnabled = n > 0
            previous.alpha = if (previous.isEnabled) 1f else 0.45f
            next.alpha = if (next.isEnabled) 1f else 0.45f
            reset.alpha = previous.alpha
        }

        val panel = box.column {
            gap(12)
            card {
                row(h = 44) {
                    text("Начать с", 16, INK, true)
                    gap(8)
                    stamp = text("", 16, ACCENT, true)
                    space()
                    total = text("", 14, SOFT)
                }
                graph = put(WaveView(context), FILL, 76).apply {
                    preview = ::marker
                    select = ::seek
                }
                slider = put(SeekBar(context), FILL, 44)
                slider.contentDescription = "Начало мелодии в секундах"
                slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(view: SeekBar) {
                        stop()
                    }

                    override fun onProgressChanged(view: SeekBar, n: Int, user: Boolean) {
                        if (user) {
                            draft = draft.copy(startSecond = n, durationMs = duration())
                            marker(n)
                            graph.display(selection.waves[draft.sound], duration(), n)
                        }
                    }

                    override fun onStopTrackingTouch(view: SeekBar) {
                        seek(view.progress)
                    }
                })
                row {
                    previous = text("−1 с", 15, SECONDARY, true, 60, 48, center = true).apply {
                        round(TINT, 15)
                        tap("На секунду раньше") { seek(draft.startSecond - 1) }
                    }
                    gap(8)
                    reset = text("С начала песни", 14, SECONDARY, true, 0, 48, 1f, true).apply {
                        fit(11, 14)
                        tap("С начала песни") { seek(0) }
                    }
                    gap(8)
                    next = text("+1 с", 15, SECONDARY, true, 60, 48, center = true).apply {
                        round(TINT, 15)
                        tap("На секунду позже") { seek(draft.startSecond + 1) }
                    }
                }
                gap(9)
                line()
                scan = text("", 15, ACCENT, true, h = 48, center = true).apply {
                    fit(12, 15)
                    tap { scanOrCancel() }
                }
                suggestion = text("", 15, ACCENT, true, h = 48, center = true).apply {
                    fit(11, 15)
                    tap {
                        val at = selection.waves[draft.sound]?.suggestion
                        if (at != null) seek(at)
                    }
                }
                help = text("", 13, SOFT, center = true).apply { pads(3, 8) }
            }
        }
        bindings += {
            val ms = duration()
            val show = draft.sound.isTrack() && ms >= 5_000 && job == null
            panel.visibility = if (show) View.VISIBLE else View.GONE
            if (show) {
                val wave = selection.waves[draft.sound]
                val request = selection.request
                val limited = ms > WAVE_LIMIT_MS
                val failed = selection.failedScan == draft.sound
                val at = wave?.suggestion
                if (!slider.isPressed) {
                    slider.max = maxStartSecond(ms)
                    marker(draft.startSecond)
                }
                total.label(audioTime(ms / 1000))
                graph.visibility = if (wave == null) View.GONE else View.VISIBLE
                graph.display(wave, ms, draft.startSecond)
                scan.visibility = if (wave == null) View.VISIBLE else View.GONE
                scan.label(
                    when {
                        request != null -> "График ${request.percent}%    ·    Отменить"
                        failed -> "Повторить анализ"
                        else -> "Показать график"
                    },
                )
                suggestion.visibility = if (at == null) View.GONE else View.VISIBLE
                if (at != null) suggestion.label("Выбрать и послушать с " + audioTime(at))
                val tip = when {
                    failed -> "График недоступен. Выбери начало ползунком."
                    wave != null && at == null -> "Не найдено двух секунд устойчивого звука. Проверь трек на слух."
                    wave != null -> "Нажми на график, чтобы выбрать начало."
                    request != null -> "Анализ не меняет выбранную секунду."
                    else -> "Найдём громкий фрагмент без изменения песни."
                }
                help.label(if (limited && !failed) "$tip График покажет первые 10 минут." else tip)
                help.setTextColor(if (failed || wave != null && at == null) ACCENT else SOFT)
            }
        }
    }

    private fun controls(box: Stack) = with(host) {
        box.card {
            lateinit var percent: TextView
            row(h = 45) {
                icon(R.drawable.ic_volume, ACCENT)
                gap(10)
                text("Громкость", 16, INK, true)
                space()
                percent = text("${draft.volume}%", 16, ACCENT, true)
            }
            val slider = put(SeekBar(context), FILL, 44)
            slider.contentDescription = "Громкость выбранного будильника"
            slider.min = 1
            slider.max = 20
            slider.progress = draft.volume / 5
            slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: SeekBar, n: Int, user: Boolean) {
                    if (user) {
                        draft = draft.copy(volume = n * 5)
                        percent.text = getString(R.string.percent, draft.volume)
                        if (playing != null) player.volume(draft.volume)
                    }
                }

                override fun onStartTrackingTouch(view: SeekBar) {}

                override fun onStopTrackingTouch(view: SeekBar) {}
            })
            val detail = text("", 13, SOFT)
            detail.tap("Открыть системную громкость будильника") { showVolume() }
            bindings += {
                detail.label(if (muted) "Включи громкость будильника на телефоне" else "Доля от системной громкости будильника")
                detail.setTextColor(if (muted) ERROR else SOFT)
            }
            gap(12)
            line()
            fun fadeLabel() = if (draft.fade == 0) "Выключено" else "За ${draft.fade} с"

            lateinit var fade: OptionViews
            fade = option(R.drawable.ic_rise, "Плавное нарастание", fadeLabel()) {
                options(
                    "Плавное нарастание",
                    listOf(0, 15, 30, 60, 120).map { seconds ->
                        (if (seconds == 0) "Выключить" else "За $seconds с") to {
                            draft = draft.copy(fade = seconds)
                            fade.info?.label(fadeLabel())
                        }
                    },
                )
            }
            line(49)
            lateinit var vibrator: OptionViews
            vibrator = option(R.drawable.ic_vibration, "Вибрация", toggle = draft.vibrate) {
                draft = draft.copy(vibrate = !draft.vibrate)
                vibrator.check(draft.vibrate)
            }
        }
    }
}
