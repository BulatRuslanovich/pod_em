package dev.risemath.ui

import android.content.Context
import android.graphics.Color
import dev.risemath.MainActivity
import dev.risemath.R
import dev.risemath.data.prefs

enum class Skin(
    val title: String,
    val style: Int,
    val dawn: Int,
    val dusk: Int,
    val bg: Int,
    val card: Int,
    val inset: Int,
    val line: Int,
    val ink: Int,
    val soft: Int,
    val dim: Int,
    val accent: Int,
    val secondary: Int,
    val good: Int,
    val error: Int,
    val tint: Int,
    val warm: Int,
) {
    TWILIGHT(
        "Сумерки",
        R.style.Theme_RiseMath,
        R.drawable.dawn,
        R.drawable.dusk,
        rgb(0x11111e),
        rgb(0x202032),
        rgb(0x303046),
        rgb(0x36364a),
        rgb(0xfaf9ff),
        rgb(0xb6b5cd),
        rgb(0x9898b4),
        rgb(0xffb387),
        rgb(0xbfb2ff),
        rgb(0x91dfc2),
        rgb(0xff909f),
        rgb(0x373151),
        rgb(0x443039),
    ),
    SEA(
        "Океан",
        R.style.Theme_RiseMath_Sea,
        R.drawable.ocean,
        R.drawable.ocean_night,
        rgb(0x0b1925),
        rgb(0x162b3b),
        rgb(0x223d4e),
        rgb(0x315062),
        rgb(0xf4fcff),
        rgb(0xb3cfda),
        rgb(0x91b3c3),
        rgb(0x7ce0d4),
        rgb(0x94caff),
        rgb(0x9fe5b4),
        rgb(0xff9aab),
        rgb(0x204363),
        rgb(0x174845),
    ),
    LIGHT(
        "Утро",
        R.style.Theme_RiseMath_Light,
        R.drawable.valley,
        R.drawable.valley_night,
        rgb(0xf6f3f5),
        rgb(0xffffff),
        rgb(0xece7ee),
        rgb(0xddd8e3),
        rgb(0x282133),
        rgb(0x585160),
        rgb(0x655f70),
        rgb(0x9f4020),
        rgb(0x5d459c),
        rgb(0x147457),
        rgb(0xaf2241),
        rgb(0xf0ebff),
        rgb(0xffe6d9),
    );

    fun art(enabled: Boolean) = if (enabled) dawn else dusk
}

private fun rgb(color: Int) = color or Color.BLACK

fun Context.chosenSkin(): Skin {
    val name = prefs.getString("skin", null)
    return Skin.values().firstOrNull { it.name == name } ?: Skin.TWILIGHT
}

private var selectedSkin: Skin? = null
val skin get() = selectedSkin ?: Skin.TWILIGHT

fun MainActivity.loadTheme() {
    selectedSkin = chosenSkin()
    setTheme(skin.style)
}

val BG get() = skin.bg
val CARD get() = skin.card
val INSET get() = skin.inset
val LINE get() = skin.line
val INK get() = skin.ink
val SOFT get() = skin.soft
val DIM get() = skin.dim
val ACCENT get() = skin.accent
val SECONDARY get() = skin.secondary
val SUCCESS get() = skin.good
val ERROR get() = skin.error
val TINT get() = skin.tint
val WARM get() = skin.warm
