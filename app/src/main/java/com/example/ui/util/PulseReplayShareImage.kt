package com.example.ui.util

import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.ColorUtils
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.example.R
import com.example.assistant.PulseReplaySnapshot
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale

/** Renders a 1080x1920 shareable PNG summary card for Pulse Replay. */
internal object PulseReplayShareImage {
    private val regular by lazy { Typeface.create("sans-serif", Typeface.NORMAL) }
    private val medium by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val bold by lazy { Typeface.create("sans-serif", Typeface.BOLD) }

    suspend fun create(context: Context, snapshot: PulseReplaySnapshot): File = withContext(AppDispatchers.Io) {
        val topArtistUrl = snapshot.topArtists.firstOrNull()?.imageUrl
            ?.takeIf { it.isNotBlank() }
            ?: snapshot.topSongs.firstOrNull()?.coverUrl.orEmpty()

        val artistBitmap: Bitmap? = if (topArtistUrl.isNotBlank()) {
            withTimeoutOrNull(2_000L) {
                try {
                    val result = context.imageLoader.execute(
                        ImageRequest.Builder(context)
                            .data(providerArtworkUrl(topArtistUrl, 360))
                            .size(360)
                            .allowHardware(false)
                            .interceptorDispatcher(AppDispatchers.Io)
                            .fetcherDispatcher(AppDispatchers.Io)
                            .decoderDispatcher(AppDispatchers.CpuBounded)
                            .build()
                    )
                    ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
        } else null

        ensureActive()
        var bitmap: Bitmap? = null
        var file: File? = null
        try {
            withContext(AppDispatchers.CpuBounded) {
                bitmap = renderSummary(context, snapshot, artistBitmap)
            }
            val dir = File(context.cacheDir, "listening-stats").apply { check(isDirectory || mkdirs()) }
            file = File.createTempFile("WavTape-PulseReplay-${snapshot.year}-", ".png", dir)
            file.outputStream().use {
                check(checkNotNull(bitmap).compress(Bitmap.CompressFormat.PNG, 100, it)) {
                    "Pulse Replay image could not be saved"
                }
            }
            ensureActive()
            file
        } catch (error: Exception) {
            file?.delete()
            throw error
        } finally {
            bitmap?.recycle()
        }
    }

    private fun renderSummary(context: Context, snapshot: PulseReplaySnapshot, artistBitmap: Bitmap?): Bitmap {
        val output = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.scale(1.5f, 1.5f) // 720 x 1280 logical space
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Rich midnight sapphire-indigo gradient matching the Replay finale and WavTape identity.
        paint.shader = LinearGradient(
            0f, 0f, 720f, 1280f,
            intArrayOf(
                Color.rgb(12, 22, 58),
                Color.rgb(20, 32, 78),
                Color.rgb(11, 20, 50),
                Color.rgb(8, 28, 56)
            ),
            floatArrayOf(0f, 0.35f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 720f, 1280f, paint)

        // Soft ambient top-left cyan & bottom-right indigo-blue glow.
        paint.shader = RadialGradient(
            180f, 260f, 440f,
            intArrayOf(ColorUtils.setAlphaComponent(Color.rgb(0, 210, 255), 55), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 720f, 1280f, paint)
        paint.shader = RadialGradient(
            620f, 1080f, 520f,
            intArrayOf(ColorUtils.setAlphaComponent(Color.rgb(106, 130, 255), 60), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 720f, 1280f, paint)

        // Top bar: "Pulse Replay 'XX" on left, WavTape lockup on right.
        canvas.drawLabel("Pulse Replay '${snapshot.shortYear}", 48f, 98f, 22f, 340f, Color.WHITE, bold = true)
        drawLockup(canvas, context)

        // Hero row: circular top artist avatar + "Your <Year>" stacked title.
        val cx = 148f
        val cy = 278f
        val r = 92f
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f
        paint.color = ColorUtils.setAlphaComponent(Color.rgb(138, 225, 255), 115)
        canvas.drawCircle(cx, cy, r + 14f, paint)
        paint.strokeWidth = 1.5f
        paint.color = ColorUtils.setAlphaComponent(Color.WHITE, 60)
        canvas.drawCircle(cx, cy, r + 28f, paint)
        paint.style = Paint.Style.FILL

        val circleRect = RectF(cx - r, cy - r, cx + r, cy + r)
        val clipPath = Path().apply { addOval(circleRect, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawColor(Color.rgb(20, 42, 84))
        if (artistBitmap != null && !artistBitmap.isRecycled) {
            val side = minOf(artistBitmap.width, artistBitmap.height)
            val l = (artistBitmap.width - side) / 2
            val t = (artistBitmap.height - side) / 2
            canvas.drawBitmap(artistBitmap, Rect(l, t, l + side, t + side), circleRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            val initial = snapshot.topArtists.firstOrNull()?.name?.take(1)?.uppercase(Locale.getDefault()) ?: "W"
            canvas.drawLabel(initial, cx - 22f, cy + 24f, 64f, 80f, Color.WHITE, bold = true)
        }
        canvas.restore()

        canvas.drawLabel("Your", 282f, 260f, 58f, 390f, Color.WHITE, bold = true)
        canvas.drawLabel(snapshot.year.toString(), 282f, 336f, 76f, 390f, Color.rgb(112, 232, 255), bold = true)

        // Subtle divider line
        paint.color = ColorUtils.setAlphaComponent(Color.WHITE, 32)
        canvas.drawRect(48f, 434f, 672f, 435.5f, paint)

        // Two-column rankings: Top artists (left) | Top songs (right)
        val muted = Color.rgb(184, 200, 228)
        val rankColor = Color.rgb(112, 232, 255)
        canvas.drawLabel("Top artists", 48f, 488f, 19f, 280f, muted, bold = false)
        canvas.drawLabel("Top songs", 376f, 488f, 19f, 290f, muted, bold = false)

        snapshot.topArtists.take(5).forEachIndexed { idx, artist ->
            val y = 546f + idx * 62f
            canvas.drawLabel((idx + 1).toString(), 48f, y, 25f, 30f, rankColor, bold = true)
            canvas.drawLabel(artist.name, 88f, y, 25f, 258f, Color.WHITE, bold = true)
        }
        snapshot.topSongs.take(5).forEachIndexed { idx, song ->
            val y = 546f + idx * 62f
            canvas.drawLabel((idx + 1).toString(), 376f, y, 25f, 30f, rankColor, bold = true)
            canvas.drawLabel(song.title, 416f, y, 25f, 256f, Color.WHITE, bold = true)
        }

        // Bottom metrics divider
        paint.color = ColorUtils.setAlphaComponent(Color.WHITE, 32)
        canvas.drawRect(48f, 900f, 672f, 901.5f, paint)

        // Minutes listened & Top genre
        canvas.drawLabel("Minutes listened", 48f, 956f, 19f, 280f, muted, bold = false)
        canvas.drawLabel(String.format(Locale.getDefault(), "%,d", snapshot.totalMinutes), 48f, 1022f, 52f, 290f, Color.WHITE, bold = true)

        val genreLabel = snapshot.topGenres.firstOrNull() ?: "Eclectic"
        canvas.drawLabel("Top genre", 376f, 956f, 19f, 290f, muted, bold = false)
        canvas.drawLabel(genreLabel, 376f, 1022f, 46f, 296f, Color.rgb(112, 232, 255), bold = true)

        // Footer cadence label
        canvas.drawLabel("WavTape AI Pulse • ${snapshot.updatedOnLabel}", 48f, 1216f, 17f, 624f, ColorUtils.setAlphaComponent(muted, 180), bold = false)

        return output
    }

    private fun drawLockup(canvas: Canvas, context: Context) {
        val lockup = context.getDrawable(R.drawable.wavtape_lockup) ?: return
        val aspect = lockup.intrinsicWidth.toFloat() / lockup.intrinsicHeight.coerceAtLeast(1)
        val width = 172f
        val height = width / aspect.coerceAtLeast(0.01f)
        val left = 672f - width
        val top = 92f - height / 2f
        val bmpW = (width * 1.5f).toInt().coerceAtLeast(1)
        val bmpH = (height * 1.5f).toInt().coerceAtLeast(1)
        val rendered = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        try {
            lockup.setBounds(0, 0, bmpW, bmpH)
            lockup.draw(Canvas(rendered))
            canvas.drawBitmap(
                rendered,
                null,
                RectF(left, top, left + width, top + height),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            )
        } finally {
            rendered.recycle()
        }
    }

    private fun Canvas.drawLabel(
        text: String,
        x: Float,
        baseline: Float,
        size: Float,
        maxWidth: Float,
        color: Int,
        bold: Boolean
    ) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            typeface = if (bold) PulseReplayShareImage.bold else medium
            this.color = color
        }
        val clipped = TextUtils.ellipsize(text, paint, maxWidth, TextUtils.TruncateAt.END).toString()
        drawText(clipped, x, baseline, paint)
    }
}
