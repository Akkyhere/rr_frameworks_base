/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.rr.island.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.min
import kotlin.math.sin

/** The songs Remixer's stage plays to [beat], and how far into the one that's on it is. */
internal class SampleSongs(private val beat: SampleBeat) {
    class Song(
        val title: String,
        val artist: String,
        /** In ms. */
        val length: Long,
        /** The cover's colour, the one after it and its dark tone, as [IslandFace] has them. */
        val color: Int,
        val second: Int,
        val deep: Int,
        private val paint: (Canvas, Paint) -> Unit,
    ) {
        /** The cover for the card, and for the pill. */
        val cover: Bitmap by lazy(LazyThreadSafetyMode.NONE) { print(COVER_PX) }
        val small: Bitmap by lazy(LazyThreadSafetyMode.NONE) { print(SMALL_PX) }

        private fun print(px: Int): Bitmap {
            val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            c.scale(px / SIZE, px / SIZE)
            paint(c, Paint(Paint.ANTI_ALIAS_FLAG))
            return b
        }
    }

    private val songs = arrayOf(
        Song("Night Circuit", "Vera Lane", 258_000L, 0xFFFF5C8A.toInt(), 0xFFA98BFF.toInt(),
            0xFF4B1470.toInt(), ::circuit),
        Song("Glass Tide", "Low Harbor", 221_000L, 0xFF4FD9C4.toInt(), 0xFF7DB6FF.toInt(),
            0xFF0B5A70.toInt(), ::tide),
        Song("Slow Gold", "Paper Suns", 194_000L, 0xFFFFB648.toInt(), 0xFFFF6B4A.toInt(),
            0xFF8F3208.toInt(), ::gold),
        Song("Second Bloom", "Iris Motel", 236_000L, 0xFFB49BFF.toInt(), 0xFFF6A6FF.toInt(),
            0xFF3B2A9B.toInt(), ::bloom),
    )
    private var index = 0
    private var from = START_MS
    private var fromAt = 0L
    private var swapAt = 0L

    val song: Song get() = songs[index]
    /** The one before, until [swap] has run. */
    var last = songs[0]
        private set

    /** The song [places] after this one. */
    fun next(places: Int): Song = songs[(index + places) % songs.size]

    fun position(now: Long): Long =
        min(from + if (beat.playing && fromAt != 0L) now - fromAt else 0L, song.length)

    fun seek(fraction: Float, now: Long) {
        from = (fraction * song.length).toLong()
        fromAt = now
    }

    fun play(on: Boolean, now: Long) {
        from = position(now)
        fromAt = now
        beat.playing = on
    }

    fun skip(places: Int, now: Long) {
        last = song
        index = Math.floorMod(index + places, songs.size)
        from = 0L
        fromAt = now
        swapAt = now
    }

    /** Moves on to [now]. Whether that began another song. */
    fun step(now: Long): Boolean {
        if (fromAt == 0L) fromAt = now
        if (!beat.playing || position(now) < song.length) return false
        skip(1, now)
        return true
    }

    /** 0 to 1 of the fade from [last]. */
    fun swap(now: Long): Float {
        val t = ((now - swapAt) / SWAP_MS).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun color(now: Long): Int = IslandRenderer.blend(last.color, song.color, swap(now))

    fun second(now: Long): Int = IslandRenderer.blend(last.second, song.second, swap(now))

    private companion object {
        const val START_MS = 72_000L
        const val SWAP_MS = 260f
        const val SIZE = 160f
        const val COVER_PX = 192
        const val SMALL_PX = 72

        fun wash(c: Canvas, p: Paint, x: Float, vararg stops: Pair<Float, Int>) {
            p.shader = LinearGradient(0f, 0f, x, SIZE, IntArray(stops.size) { stops[it].second },
                FloatArray(stops.size) { stops[it].first }, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, SIZE, SIZE, p)
            p.shader = null
        }

        fun circuit(c: Canvas, p: Paint) {
            wash(c, p, 0f, 0f to 0xFF240046.toInt(), 0.55f to 0xFF7B2CBF.toInt(), 1f to 0xFFFF4D6D.toInt())
            p.shader = LinearGradient(0f, 62f, 0f, 142f, 0xFFFFE08A.toInt(), 0xFFFF6B4A.toInt(),
                Shader.TileMode.CLAMP)
            c.drawCircle(80f, 100f, 42f, p)
            p.shader = null
            p.color = 0xFF8F2FA8.toInt()
            c.save()
            c.clipPath(Path().apply { addCircle(80f, 100f, 42f, Path.Direction.CW) })
            for (i in 0 until 6) c.drawRect(30f, 98f + 8f * i, 130f, 99.6f + 8.75f * i, p)
            c.restore()
            p.color = 0xFF1B0333.toInt()
            val hills = floatArrayOf(0f, 138f, 28f, 118f, 52f, 136f, 82f, 124f, 112f, 140f, 136f, 120f,
                160f, 134f, 160f, 160f, 0f, 160f)
            c.drawPath(Path().apply {
                moveTo(hills[0], hills[1])
                for (i in 2 until hills.size step 2) lineTo(hills[i], hills[i + 1])
                close()
            }, p)
        }

        fun tide(c: Canvas, p: Paint) {
            wash(c, p, 0f, 0f to 0xFFEAF8EF.toInt(), 0.45f to 0xFF8FE0CF.toInt(), 1f to 0xFF0B5E73.toInt())
            p.color = 0xFFFFF6DC.toInt()
            c.drawCircle(112f, 46f, 17f, p)
            val colors = intArrayOf(0xFF35B3A7.toInt(), 0xFF16838E.toInt(), 0xFF0B5A70.toInt(),
                0xFF073B50.toInt())
            val tops = floatArrayOf(78f, 100f, 121f, 141f)
            val swells = floatArrayOf(13f, 12f, 10f, 8f)
            val wave = Path()
            for (k in colors.indices) {
                wave.rewind()
                wave.moveTo(0f, SIZE)
                for (x in 0..160 step 4) {
                    wave.lineTo(x.toFloat(), tops[k] + swells[k] *
                        (0.55f * sin(x / 23f + 1.7f * k) + 0.2f * sin(x / 11f + k)))
                }
                wave.lineTo(SIZE, SIZE)
                wave.close()
                p.color = colors[k]
                c.drawPath(wave, p)
            }
        }

        fun gold(c: Canvas, p: Paint) {
            wash(c, p, SIZE, 0f to 0xFF3A1500.toInt(), 1f to 0xFF8F3208.toInt())
            p.color = 0xEBE4572E.toInt()
            c.drawCircle(58f, 98f, 46f, p)
            p.color = 0xEBF08A24.toInt()
            c.drawCircle(92f, 78f, 42f, p)
            p.color = 0xEBFFC857.toInt()
            c.drawCircle(74f, 56f, 30f, p)
            p.color = 0xFF3A1500.toInt()
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2f
            for (i in 0 until 5) c.drawCircle(74f, 56f, 6f + 5.5f * i, p)
        }

        fun bloom(c: Canvas, p: Paint) {
            wash(c, p, 0f, 0f to 0xFF12103A.toInt(), 1f to 0xFF3B2A9B.toInt())
            for (i in 0 until 16) {
                val inner = i >= 8
                p.color = if (inner) 0xE0F6A6FF.toInt() else 0xE08F7BFF.toInt()
                c.save()
                c.rotate(45f * i + if (inner) 22.5f else 0f, 80f, 84f)
                if (inner) c.drawOval(71f, 39f, 89f, 79f, p) else c.drawOval(66f, 12f, 94f, 72f, p)
                c.restore()
            }
            p.color = 0xFFFFE7A8.toInt()
            c.drawCircle(80f, 84f, 11f, p)
        }
    }
}
