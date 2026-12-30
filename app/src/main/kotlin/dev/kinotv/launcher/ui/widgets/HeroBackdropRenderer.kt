package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import dev.kinotv.launcher.R
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.CoverAspect
import dev.kinotv.launcher.ui.HeroVisualKind
import dev.kinotv.launcher.ui.Theme
import java.io.File
import java.nio.ShortBuffer
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Renders tvOS 26 studio radial backdrops with centered app emblems (matching IMG_2614.png)
 * and M6.11b disk-cached dynamic covers (16:9 widescreen & square album art bloom).
 * Runs strictly off the UI thread inside MediaWorkPool. Output is bounded to 1280x720 RGB_565
 * (~1.76 MiB; OOM fallback 640x360) and cached in the existing ImageCache.
 */
internal object HeroBackdropRenderer {
    const val HERO_W = 1280
    const val HERO_H = 720
    private const val FALLBACK_W = 640
    private const val FALLBACK_H = 360

    private const val EMBLEM_CX = 640f
    private const val EMBLEM_CY = 278f

    fun render(
        context: Context,
        spec: HeroView.HeroSpec,
        iconLoader: AppIconLoader?,
        onCorruptCover: ((File) -> Unit)? = null
    ): Bitmap? {
        return when (spec.visualKind) {
            HeroVisualKind.WALLPAPER, HeroVisualKind.LOCAL_SHOWCASE ->
                HeroView.decodeOrFallback(context, spec.wallpaperId)
            HeroVisualKind.APP_EMBLEM ->
                renderEmblemBackdrop(context, spec, iconLoader)
            HeroVisualKind.DYNAMIC_COVER ->
                renderDynamicCover(context, spec, iconLoader, onCorruptCover)
        }
    }

    private fun renderDynamicCover(
        context: Context,
        spec: HeroView.HeroSpec,
        iconLoader: AppIconLoader?,
        onCorruptCover: ((File) -> Unit)?
    ): Bitmap? {
        val file = spec.localCoverFile
        if (file == null || !file.isFile || file.length() <= 0L) {
            if (file != null) onCorruptCover?.invoke(file)
            return HeroView.decodeOrFallback(context, spec.wallpaperId)
        }
        val aspect = spec.localCoverAspect ?: CoverAspect.WIDESCREEN_16_9
        return when (aspect) {
            CoverAspect.WIDESCREEN_16_9 -> {
                val decoded = decodeFileCapped(file, HERO_W, HERO_H, Bitmap.Config.RGB_565)
                if (decoded == null) {
                    onCorruptCover?.invoke(file)
                    return HeroView.decodeOrFallback(context, spec.wallpaperId)
                }
                if (decoded.width == HERO_W && decoded.height == HERO_H && decoded.config == Bitmap.Config.RGB_565) {
                    return decoded
                }
                val out = allocateRgb565() ?: return decoded
                try {
                    val canvas = Canvas(out)
                    val bw = decoded.width.toFloat()
                    val bh = decoded.height.toFloat()
                    val scale = maxOf(out.width / bw.coerceAtLeast(1f), out.height / bh.coerceAtLeast(1f))
                    val drawW = bw * scale
                    val drawH = bh * scale
                    val left = (out.width - drawW) / 2f
                    val top = (out.height - drawH) / 2f
                    canvas.drawBitmap(
                        decoded,
                        null,
                        RectF(left, top, left + drawW, top + drawH),
                        Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
                    )
                    out
                } finally {
                    if (!decoded.isRecycled && decoded !== out) decoded.recycle()
                }
            }
            CoverAspect.SQUARE_ALBUM -> {
                val decoded = decodeFileCapped(file, 384, 384, Bitmap.Config.ARGB_8888)
                if (decoded == null) {
                    onCorruptCover?.invoke(file)
                    return renderEmblemBackdrop(context, spec, iconLoader)
                }
                val out = allocateRgb565() ?: run {
                    decoded.recycle()
                    return renderEmblemBackdrop(context, spec, iconLoader)
                }
                try {
                    val canvas = Canvas(out)
                    val scale = out.width.toFloat() / HERO_W.toFloat()
                    val cx = EMBLEM_CX * scale
                    val cy = EMBLEM_CY * scale
                    val seedColor = sampleAverageColor(decoded)
                    val palette = studioRadialPalette(seedColor)
                    drawStudioBackdrop(out, cx, cy, palette, scale)

                    // Subtle enlarged translucent halo glow behind the album card
                    val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            cx, cy, 290f * scale,
                            intArrayOf(withAlpha(seedColor, 0x56), withAlpha(seedColor, 0x1A), 0x00000000),
                            floatArrayOf(0f, 0.55f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawCircle(cx, cy, 290f * scale, haloPaint)

                    // Centered crisp Apple tvOS Music square album card (308x308, r=28)
                    val cardSide = 308f * scale
                    val cardRadius = 28f * scale
                    drawShowcaseCardBitmap(canvas, decoded, cx, cy, cardSide, cardSide, cardRadius, scale)
                    out
                } finally {
                    if (!decoded.isRecycled) decoded.recycle()
                }
            }
        }
    }

    private fun decodeFileCapped(
        file: File,
        maxW: Int,
        maxH: Int,
        config: Bitmap.Config
    ): Bitmap? {
        val tempStorage = decodeTempStorageRef.getAndSet(null) ?: ByteArray(DECODE_TEMP_STORAGE_BYTES)
        return try {
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
                inTempStorage = tempStorage
            }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = config
                inDither = true
                inTempStorage = tempStorage
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Throwable) {
            null
        } finally {
            decodeTempStorageRef.compareAndSet(null, tempStorage)
        }
    }

    private fun sampleAverageColor(bmp: Bitmap): Int {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return 0xFFA8121D.toInt()
        var r = 0L; var g = 0L; var b = 0L; var count = 0L
        val stepX = maxOf(1, w / 8)
        val stepY = maxOf(1, h / 8)
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val p = bmp.getPixel(x, y)
                r += Color.red(p)
                g += Color.green(p)
                b += Color.blue(p)
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count == 0L) 0xFFA8121D.toInt() else Color.rgb((r / count).toInt(), (g / count).toInt(), (b / count).toInt())
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    /**
     * Derives a rich dark studio 3-stop radial palette from any seed color.
     * Clamps luminance so bright white/yellow icons never wash out top clock or dock Liquid Glass.
     */
    internal fun studioRadialPalette(seedColor: Int): Triple<Int, Int, Int> {
        val hsv = FloatArray(3)
        Color.colorToHSV(seedColor, hsv)
        val sat = hsv[1].coerceAtMost(0.88f)
        val centerV = (hsv[2] * 0.56f).coerceIn(0.24f, 0.48f)
        val midV = (centerV * 0.42f).coerceIn(0.11f, 0.22f)
        val edgeV = 0.055f

        val center = Color.HSVToColor(floatArrayOf(hsv[0], sat * 0.90f, centerV))
        val mid = Color.HSVToColor(floatArrayOf(hsv[0], sat * 0.95f, midV))
        val edge = Color.HSVToColor(floatArrayOf(hsv[0], sat, edgeV))
        return Triple(center, mid, edge)
    }

    private fun renderEmblemBackdrop(
        context: Context,
        spec: HeroView.HeroSpec,
        iconLoader: AppIconLoader?
    ): Bitmap? {
        val item = spec.emblemItem
        val canonicalKey = resolveCanonicalKey(spec, iconLoader)
        val bmp = allocateRgb565() ?: return null
        val canvas = Canvas(bmp)
        val scale = bmp.width.toFloat() / HERO_W.toFloat()
        val cx = EMBLEM_CX * scale
        val cy = EMBLEM_CY * scale

        val palette = resolvePalette(canonicalKey, spec, iconLoader)
        drawStudioBackdrop(bmp, cx, cy, palette, scale)

        when (canonicalKey) {
            "local:settings" -> drawSettingsGearsEmblem(canvas, cx, cy, scale)
            "local:receiver", "app.airshow.tv" -> drawAirPlayEmblem(canvas, cx, cy, scale)
            "com.amazon.cloud9", "local:browser", "silk" ->
                drawCircularCutoutIcon(context, canvas, R.drawable.ic_tile_internet, 249f, 150f, 102f, cx, cy, 248f * scale, scale)
            "com.amazon.venezia", "local:store", "store" ->
                drawAppStoreEmblem(canvas, cx, cy, scale)
            "local:yt_music", "music", "com.google.android.apps.youtube.music", "com.amazon.firetv.youtube.music" ->
                drawYtMusicEmblem(canvas, cx, cy, 118f * scale, scale)
            "local:search" ->
                drawVectorEmblem(context, canvas, R.drawable.ic_panel_search, cx, cy, 198f * scale, 0xECFFFFFF.toInt(), scale)
            "com.spotify.tv.android", "spotify" ->
                drawCircularCutoutIcon(context, canvas, R.drawable.ic_tile_spotify, 250f, 150f, 106f, cx, cy, 240f * scale, scale)
            "com.amazon.avod", "com.amazon.firebat", "com.amazon.avod.thirdpartyclient", "primevideo" ->
                drawShowcaseCardDrawable(context, canvas, R.drawable.ic_tile_primevideo, cx, cy, 336f * scale, 202f * scale, 30f * scale, scale)
            "org.videolan.vlc", "vlc" ->
                drawShowcaseCardDrawable(context, canvas, R.drawable.ic_tile_vlc, cx, cy, 336f * scale, 202f * scale, 30f * scale, scale)
            "games" ->
                drawShowcaseCardDrawable(context, canvas, R.drawable.ic_tile_games, cx, cy, 336f * scale, 202f * scale, 30f * scale, scale)
            "photos" ->
                drawShowcaseCardDrawable(context, canvas, R.drawable.ic_tile_photos, cx, cy, 336f * scale, 202f * scale, 30f * scale, scale)
            else -> {
                val resId = iconLoader?.builtInIconRes(canonicalKey)
                if (resId != null) {
                    drawVectorEmblem(context, canvas, resId, cx, cy, 196f * scale, 0xF0FFFFFF.toInt(), scale)
                } else {
                    val loaded = item?.let { iconLoader?.cachedOrLoadIconForHero(it) }
                    if (loaded != null && !loaded.bitmap.isRecycled) {
                        val cardW = (if (loaded.isBanner) 336f else 224f) * scale
                        val cardH = (if (loaded.isBanner) 202f else 224f) * scale
                        val radius = (if (loaded.isBanner) 30f else 50f) * scale
                        drawShowcaseCardBitmap(canvas, loaded.bitmap, cx, cy, cardW, cardH, radius, scale)
                    } else {
                        val letter = item?.name?.trim()?.firstOrNull()?.uppercaseChar()?.toString()
                            ?: canonicalKey.removePrefix("app:").removePrefix("local:").removePrefix("folder:")
                                .firstOrNull()?.uppercaseChar()?.toString()
                            ?: "K"
                        drawMonogramSquircle(canvas, letter, cx, cy, 224f * scale, 50f * scale, scale)
                    }
                }
            }
        }
        return bmp
    }

    private fun allocateRgb565(): Bitmap? {
        return try {
            Bitmap.createBitmap(HERO_W, HERO_H, Bitmap.Config.RGB_565)
        } catch (_: OutOfMemoryError) {
            try {
                Bitmap.createBitmap(FALLBACK_W, FALLBACK_H, Bitmap.Config.RGB_565)
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    private fun resolveCanonicalKey(spec: HeroView.HeroSpec, iconLoader: AppIconLoader?): String {
        val item = spec.emblemItem
        if (item != null) {
            iconLoader?.artworkKey(item)?.let { return it }
            item.packageName?.let { return it }
        }
        val raw = spec.emblemItemId?.raw.orEmpty()
        return if (raw.startsWith("app:")) raw.removePrefix("app:") else raw
    }

    private fun resolvePalette(
        canonicalKey: String,
        spec: HeroView.HeroSpec,
        iconLoader: AppIconLoader?
    ): Triple<Int, Int, Int> = when (canonicalKey) {
        "local:settings" -> Triple(0xFF282A30.toInt(), 0xFF16181C.toInt(), 0xFF0A0B0E.toInt())
        "local:receiver", "app.airshow.tv" -> Triple(0xFFC95B12.toInt(), 0xFF5E2408.toInt(), 0xFF120703.toInt())
        "com.amazon.cloud9", "local:browser", "silk" -> Triple(0xFF1466C2.toInt(), 0xFF0A2954.toInt(), 0xFF050C1C.toInt())
        "com.amazon.venezia", "local:store", "store" -> Triple(0xFF0C72E8.toInt(), 0xFF072B66.toInt(), 0xFF040D20.toInt())
        "local:yt_music", "music", "com.google.android.apps.youtube.music", "com.amazon.firetv.youtube.music" ->
            Triple(0xFFA8121D.toInt(), 0xFF42080E.toInt(), 0xFF110305.toInt())
        "local:search" -> Triple(0xFF323742.toInt(), 0xFF171A21.toInt(), 0xFF0A0B0F.toInt())
        "com.spotify.tv.android", "spotify" -> Triple(0xFF105E2E.toInt(), 0xFF082916.toInt(), 0xFF050D08.toInt())
        "com.amazon.avod", "com.amazon.firebat", "com.amazon.avod.thirdpartyclient", "primevideo" ->
            Triple(0xFF0B57B8.toInt(), 0xFF07224D.toInt(), 0xFF040B1A.toInt())
        "org.videolan.vlc", "vlc" -> Triple(0xFFB85408.toInt(), 0xFF451C04.toInt(), 0xFF120802.toInt())
        else -> {
            val resId = iconLoader?.builtInIconRes(canonicalKey)
            val seed = when {
                resId != null -> colorFor(resId)
                spec.emblemItem != null -> {
                    val cached = iconLoader?.cachedOrLoadIconForHero(spec.emblemItem)
                    cached?.edgeColor ?: Theme.styleColor(spec.emblemItem.styleKey)
                }
                else -> 0xFF354D68.toInt()
            }
            studioRadialPalette(seed)
        }
    }

    private const val LUT_SIZE = 2049
    private const val LUT_MAX = LUT_SIZE - 1
    private const val INV_MID = 1f / 0.56f
    private const val INV_TAIL = 1f / 0.44f
    private const val Q12_SCALE = 4096f

    // 4x4 Bayer ordered dither + 0.5 rounding offset in Q22:
    // ((bayerIndex / 16 - 0.5) + 0.5) * 2^22 = bayerIndex * 2^18
    private val BAYER_ROUND_Q22 = intArrayOf(
         0 shl 18,  8 shl 18,  2 shl 18, 10 shl 18,
        12 shl 18,  4 shl 18, 14 shl 18,  6 shl 18,
         3 shl 18, 11 shl 18,  1 shl 18,  9 shl 18,
        15 shl 18,  7 shl 18, 13 shl 18,  5 shl 18
    )

    private class StudioLut {
        var cachedPalette: Triple<Int, Int, Int>? = null
        val rLut = IntArray(LUT_SIZE)
        val gLut = IntArray(LUT_SIZE)
        val bLut = IntArray(LUT_SIZE)

        fun ensurePalette(palette: Triple<Int, Int, Int>) {
            if (cachedPalette == palette) return
            cachedPalette = palette
            val c0r = Color.red(palette.first).toFloat()
            val c0g = Color.green(palette.first).toFloat()
            val c0b = Color.blue(palette.first).toFloat()
            val c1r = Color.red(palette.second).toFloat()
            val c1g = Color.green(palette.second).toFloat()
            val c1b = Color.blue(palette.second).toFloat()
            val c2r = Color.red(palette.third).toFloat()
            val c2g = Color.green(palette.third).toFloat()
            val c2b = Color.blue(palette.third).toFloat()

            val scaleR = (31f / 255f) * Q12_SCALE
            val scaleG = (63f / 255f) * Q12_SCALE
            val scaleB = (31f / 255f) * Q12_SCALE

            for (i in 0 until LUT_SIZE) {
                val t = sqrt(i.toFloat() / LUT_MAX.toFloat()).coerceIn(0f, 1f)
                val r: Float
                val g: Float
                val b: Float
                if (t <= 0.56f) {
                    val u = t * INV_MID
                    val s = u * u * (3f - 2f * u)
                    r = c0r + (c1r - c0r) * s
                    g = c0g + (c1g - c0g) * s
                    b = c0b + (c1b - c0b) * s
                } else {
                    val u = (t - 0.56f) * INV_TAIL
                    val s = u * u * (3f - 2f * u)
                    r = c1r + (c2r - c1r) * s
                    g = c1g + (c2g - c1g) * s
                    b = c1b + (c2b - c1b) * s
                }
                rLut[i] = (r * scaleR).roundToInt()
                gLut[i] = (g * scaleG).roundToInt()
                bLut[i] = (b * scaleB).roundToInt()
            }
        }
    }

    // Single bounded global scratch buffers (NOT ThreadLocal) so RSS stays flat and trimmable.
    private const val DECODE_TEMP_STORAGE_BYTES = 16 * 1024
    private val decodeTempStorageRef = AtomicReference<ByteArray?>(null)
    private val scratchBufferRef = AtomicReference<ShortBuffer?>(null)
    private val studioLutRef = AtomicReference<StudioLut?>(null)

    fun trimScratch() {
        decodeTempStorageRef.set(null)
        scratchBufferRef.set(null)
        studioLutRef.set(null)
    }

    internal fun hasScratchForTest(): Boolean =
        decodeTempStorageRef.get() != null || scratchBufferRef.get() != null || studioLutRef.get() != null

    internal fun drawStudioBackdropForTest(
        bmp: Bitmap,
        cx: Float,
        cy: Float,
        palette: Triple<Int, Int, Int>,
        scale: Float
    ) {
        drawStudioBackdrop(bmp, cx, cy, palette, scale)
    }

    private fun drawStudioBackdrop(
        bmp: Bitmap,
        cx: Float,
        cy: Float,
        palette: Triple<Int, Int, Int>,
        scale: Float
    ) {
        val w = bmp.width
        val h = bmp.height
        val pixelCount = w * h
        val radius = (760f * scale).coerceAtLeast(1f)
        val r2 = radius * radius
        val invR2Scale = LUT_MAX.toFloat() / r2

        val lut = studioLutRef.getAndSet(null) ?: StudioLut()
        val pooled = scratchBufferRef.getAndSet(null)
        val buf = if (pooled != null && pooled.capacity() >= pixelCount) {
            pooled
        } else {
            ShortBuffer.allocate(pixelCount)
        }
        try {
            lut.ensurePalette(palette)
            val rLut = lut.rLut
            val gLut = lut.gLut
            val bLut = lut.bLut
            val arr = buf.array()
            val anchorStart = h * 0.48f
            val invAnchorSpan = 1f / (h - anchorStart).coerceAtLeast(1f)

            var idx = 0
            for (y in 0 until h) {
                val dy = y - cy
                val dy2 = dy * dy
                val rowOff = (y and 3) shl 2
                // Seamless smoothstep bottom anchor (zero horizontal seam)
                val ay = ((y - anchorStart) * invAnchorSpan).coerceIn(0f, 1f)
                val anchorDim = 1f - 0.52f * (ay * ay * (3f - 2f * ay))
                val dimQ10 = (anchorDim * 1024f).roundToInt().coerceIn(0, 1024)

                for (x in 0 until w) {
                    val dx = x - cx
                    val dist2 = dx * dx + dy2
                    val lutIdx = if (dist2 >= r2) {
                        LUT_MAX
                    } else {
                        (dist2 * invR2Scale).toInt().coerceIn(0, LUT_MAX)
                    }

                    val d = BAYER_ROUND_Q22[rowOff + (x and 3)]
                    val r5 = ((rLut[lutIdx] * dimQ10 + d) ushr 22).coerceIn(0, 31)
                    val g6 = ((gLut[lutIdx] * dimQ10 + d) ushr 22).coerceIn(0, 63)
                    val b5 = ((bLut[lutIdx] * dimQ10 + d) ushr 22).coerceIn(0, 31)
                    arr[idx++] = ((r5 shl 11) or (g6 shl 5) or b5).toShort()
                }
            }
            buf.clear()
            buf.limit(pixelCount)
            bmp.copyPixelsFromBuffer(buf)
        } finally {
            studioLutRef.compareAndSet(null, lut)
            if (buf.capacity() <= HERO_W * HERO_H) {
                scratchBufferRef.compareAndSet(null, buf)
            }
        }
    }

    /**
     * Procedural Apple tvOS 26 Settings double-gear emblem matching IMG_2614.png:
     * inner dark titanium 24-tooth gear + outer metallic silver 32-tooth gear with 3 curved tapered spokes.
     */
    private fun drawSettingsGearsEmblem(canvas: Canvas, cx: Float, cy: Float, scale: Float) {
        val outerGear = buildGearPath(
            cx = cx,
            cy = cy,
            teeth = 32,
            outerR = 124f * scale,
            rootR = 106f * scale,
            toothTipRatio = 0.24f,
            toothBaseRatio = 0.48f
        )
        val outerRingInner = Path().apply {
            addCircle(cx, cy, 90f * scale, Path.Direction.CW)
        }
        val innerGear = buildGearPath(
            cx = cx,
            cy = cy,
            teeth = 24,
            outerR = 84f * scale,
            rootR = 71f * scale,
            toothTipRatio = 0.28f,
            toothBaseRatio = 0.50f
        )
        val innerHole = Path().apply {
            addCircle(cx, cy, 54f * scale, Path.Direction.CW)
        }

        // Compose inner dark titanium gear (ring with center cutout)
        val innerFinal = Path().apply {
            op(innerGear, innerHole, Path.Op.DIFFERENCE)
        }

        // Soft ambient drop shadow behind the assembly
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x56000000
            style = Paint.Style.FILL
        }
        canvas.save()
        canvas.translate(0f, 10f * scale)
        canvas.drawPath(outerGear, shadowPaint)
        canvas.restore()

        // Inner dark titanium gear
        val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx, cy - 84f * scale, cx, cy + 84f * scale,
                intArrayOf(0xFF626670.toInt(), 0xFF3E424A.toInt(), 0xFF2E3138.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(innerFinal, innerPaint)

        // Inner gear top specular rim
        val innerRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * scale
            color = 0x26FFFFFF
        }
        canvas.drawPath(innerFinal, innerRim)

        // Outer metallic silver ring
        val outerRing = Path().apply {
            op(outerGear, outerRingInner, Path.Op.DIFFERENCE)
        }
        // Add 3 tapered spokes + central hub
        val spokesAndHub = buildThreeSpokesPath(cx, cy, scale)
        outerRing.op(spokesAndHub, Path.Op.UNION)
        val bore = Path().apply {
            addCircle(cx, cy, 10f * scale, Path.Direction.CW)
        }
        outerRing.op(bore, Path.Op.DIFFERENCE)

        val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx, cy - 124f * scale, cx, cy + 124f * scale,
                intArrayOf(0xFFD0D4DC.toInt(), 0xFFA6AAB3.toInt(), 0xFF777B84.toInt()),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(outerRing, outerPaint)

        val outerRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * scale
            color = 0x48E4E8F0
        }
        canvas.drawPath(outerRing, outerRim)

        // Subtle inner shadow ring inside center bore
        val boreRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * scale
            color = 0x40000000
        }
        canvas.drawCircle(cx, cy, 10f * scale, boreRing)
    }

    private fun buildGearPath(
        cx: Float,
        cy: Float,
        teeth: Int,
        outerR: Float,
        rootR: Float,
        toothTipRatio: Float,
        toothBaseRatio: Float
    ): Path {
        val path = Path()
        val step = (2.0 * PI) / teeth
        val halfBase = step * (toothBaseRatio * 0.5)
        val halfTip = step * (toothTipRatio * 0.5)
        for (i in 0 until teeth) {
            val angle = -PI / 2.0 + i * step
            val a0 = angle - step * 0.5
            val a1 = angle - halfBase
            val a2 = angle - halfTip
            val a3 = angle + halfTip
            val a4 = angle + halfBase

            val p0x = cx + (rootR * cos(a0)).toFloat()
            val p0y = cy + (rootR * sin(a0)).toFloat()
            val p1x = cx + (rootR * cos(a1)).toFloat()
            val p1y = cy + (rootR * sin(a1)).toFloat()
            val p2x = cx + (outerR * cos(a2)).toFloat()
            val p2y = cy + (outerR * sin(a2)).toFloat()
            val p3x = cx + (outerR * cos(a3)).toFloat()
            val p3y = cy + (outerR * sin(a3)).toFloat()
            val p4x = cx + (rootR * cos(a4)).toFloat()
            val p4y = cy + (rootR * sin(a4)).toFloat()

            if (i == 0) path.moveTo(p0x, p0y) else path.lineTo(p0x, p0y)
            path.lineTo(p1x, p1y)
            path.lineTo(p2x, p2y)
            path.lineTo(p3x, p3y)
            path.lineTo(p4x, p4y)
        }
        path.close()
        return path
    }

    private fun buildThreeSpokesPath(cx: Float, cy: Float, scale: Float): Path {
        val path = Path()
        val hubR = 20f * scale
        val rimR = 94f * scale
        path.addCircle(cx, cy, hubR, Path.Direction.CW)

        val spokeAngles = doubleArrayOf(-PI / 2.0, PI / 6.0, 5.0 * PI / 6.0)
        val innerHalf = 8.5f * scale
        val outerHalf = 13.5f * scale
        val rStart = hubR * 0.55f

        for (ang in spokeAngles) {
            val dx = cos(ang).toFloat()
            val dy = sin(ang).toFloat()
            val px = -dy
            val py = dx

            val spoke = Path().apply {
                moveTo(cx + dx * rStart - px * innerHalf, cy + dy * rStart - py * innerHalf)
                quadTo(
                    cx + dx * (rimR * 0.52f) - px * (innerHalf * 0.85f),
                    cy + dy * (rimR * 0.52f) - py * (innerHalf * 0.85f),
                    cx + dx * rimR - px * outerHalf,
                    cy + dy * rimR - py * outerHalf
                )
                lineTo(cx + dx * rimR + px * outerHalf, cy + dy * rimR + py * outerHalf)
                quadTo(
                    cx + dx * (rimR * 0.52f) + px * (innerHalf * 0.85f),
                    cy + dy * (rimR * 0.52f) + py * (innerHalf * 0.85f),
                    cx + dx * rStart + px * innerHalf,
                    cy + dy * rStart + py * innerHalf
                )
                close()
            }
            path.op(spoke, Path.Op.UNION)
        }
        return path
    }

    private fun drawAirPlayEmblem(canvas: Canvas, cx: Float, cy: Float, scale: Float) {
        val screenW = 216f * scale
        val screenH = 142f * scale
        val screenR = 20f * scale
        val strokeW = 16f * scale
        val screenTop = cy - screenH / 2f - 12f * scale
        val screenRect = RectF(cx - screenW / 2f, screenTop, cx + screenW / 2f, screenTop + screenH)

        val standW = 248f * scale
        val standH = 18f * scale
        val standTop = screenRect.bottom + 14f * scale
        val standRect = RectF(cx - standW / 2f, standTop, cx + standW / 2f, standTop + standH)

        val playPath = Path().apply {
            val h = 32f * scale
            val w = 52f * scale
            val pcx = cx + 4f * scale
            val pcy = screenRect.centerY()
            moveTo(pcx - w * 0.48f, pcy - h)
            lineTo(pcx + w * 0.58f, pcy)
            lineTo(pcx - w * 0.48f, pcy + h)
            close()
        }

        // Soft drop shadow
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x3C000000 }
        val shadowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x3C000000
            style = Paint.Style.STROKE
            strokeWidth = strokeW
        }
        canvas.save()
        canvas.translate(0f, 10f * scale)
        canvas.drawRoundRect(screenRect, screenR, screenR, shadowStroke)
        canvas.drawRoundRect(standRect, standH / 2f, standH / 2f, shadowPaint)
        canvas.drawPath(playPath, shadowPaint)
        canvas.restore()

        val fillTint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x26FFFFFF
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(screenRect, screenR, screenR, fillTint)

        val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF5FFF8F2.toInt()
            style = Paint.Style.FILL
        }
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF5FFF8F2.toInt()
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawRoundRect(screenRect, screenR, screenR, framePaint)
        canvas.drawRoundRect(standRect, standH / 2f, standH / 2f, whitePaint)
        canvas.drawPath(playPath, whitePaint)
    }

    private fun drawAppStoreEmblem(canvas: Canvas, cx: Float, cy: Float, scale: Float) {
        val strokeW = 28f * scale
        val topX = cx
        val topY = cy - 92f * scale
        val botLeftX = cx - 88f * scale
        val botRightX = cx + 88f * scale
        val botY = cy + 88f * scale
        val barY = cy + 32f * scale
        val barLeft = cx - 102f * scale
        val barRight = cx + 102f * scale

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x40000000
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            strokeCap = Paint.Cap.ROUND
        }
        canvas.save()
        canvas.translate(0f, 10f * scale)
        canvas.drawLine(cx - 10f * scale, topY + 2f * scale, botRightX, botY, shadowPaint)
        canvas.drawLine(cx + 10f * scale, topY + 2f * scale, botLeftX, botY, shadowPaint)
        canvas.drawLine(barLeft, barY, barRight, barY, shadowPaint)
        canvas.restore()

        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            strokeCap = Paint.Cap.ROUND
            shader = LinearGradient(
                cx, topY, cx, botY,
                intArrayOf(0xF8FFFFFF.toInt(), 0xD2E8F4FF.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
        }
        val barGlassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            strokeCap = Paint.Cap.ROUND
            color = 0xE6FFFFFF.toInt()
        }
        canvas.drawLine(cx + 12f * scale, topY, botLeftX, botY, barPaint)
        canvas.drawLine(cx - 12f * scale, topY, botRightX, botY, barGlassPaint)
        canvas.drawLine(barLeft, barY, barRight, barY, barGlassPaint)
        // Subtle specular sheen highlight on top
        val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6f * scale
            strokeCap = Paint.Cap.ROUND
            color = 0x40FFFFFF
        }
        canvas.drawLine(barLeft + 6f * scale, barY - 7f * scale, barRight - 6f * scale, barY - 7f * scale, sheen)
    }

    private fun drawYtMusicEmblem(canvas: Canvas, cx: Float, cy: Float, radius: Float, scale: Float) {
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4A000000 }
        canvas.drawCircle(cx, cy + 10f * scale, radius + 2f * scale, shadowPaint)

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx - radius * 0.25f, cy - radius * 0.30f, radius * 1.35f,
                intArrayOf(0xFFFF2424.toInt(), 0xFFE60000.toInt(), 0xFFB80000.toInt()),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, radius, circlePaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 9.5f * scale
            color = 0xF7FFFFFF.toInt()
        }
        canvas.drawCircle(cx, cy, radius * 0.58f, ringPaint)

        val playPath = Path().apply {
            val h = radius * 0.30f
            val w = radius * 0.46f
            val pcx = cx + radius * 0.05f
            moveTo(pcx - w * 0.46f, cy - h)
            lineTo(pcx + w * 0.58f, cy)
            lineTo(pcx - w * 0.46f, cy + h)
            close()
        }
        val playPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF7FFFFFF.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawPath(playPath, playPaint)
    }

    private fun drawCircularCutoutIcon(
        context: Context,
        canvas: Canvas,
        resId: Int,
        srcCx: Float,
        srcCy: Float,
        srcRadius: Float,
        dstCx: Float,
        dstCy: Float,
        dstDiameter: Float,
        scale: Float
    ) {
        val src = decodeRawDrawable(context, resId) ?: return
        try {
            val dstRadius = dstDiameter / 2f
            val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x52000000 }
            canvas.drawCircle(dstCx, dstCy + 10f * scale, dstRadius + 2f * scale, shadowPaint)

            val save = canvas.save()
            val clip = Path().apply { addCircle(dstCx, dstCy, dstRadius, Path.Direction.CW) }
            canvas.clipPath(clip)
            val srcRect = Rect(
                (srcCx - srcRadius).roundToInt().coerceIn(0, src.width),
                (srcCy - srcRadius).roundToInt().coerceIn(0, src.height),
                (srcCx + srcRadius).roundToInt().coerceIn(0, src.width),
                (srcCy + srcRadius).roundToInt().coerceIn(0, src.height)
            )
            val dstRect = RectF(dstCx - dstRadius, dstCy - dstRadius, dstCx + dstRadius, dstCy + dstRadius)
            canvas.drawBitmap(src, srcRect, dstRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            canvas.restoreToCount(save)

            val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f * scale
                color = 0x30FFFFFF
            }
            canvas.drawCircle(dstCx, dstCy, dstRadius - scale, rimPaint)
        } finally {
            if (!src.isRecycled) src.recycle()
        }
    }

    private fun drawShowcaseCardDrawable(
        context: Context,
        canvas: Canvas,
        resId: Int,
        cx: Float,
        cy: Float,
        cardW: Float,
        cardH: Float,
        radius: Float,
        scale: Float
    ) {
        val src = decodeRawDrawable(context, resId) ?: return
        try {
            drawShowcaseCardBitmap(canvas, src, cx, cy, cardW, cardH, radius, scale)
        } finally {
            if (!src.isRecycled) src.recycle()
        }
    }

    private fun drawShowcaseCardBitmap(
        canvas: Canvas,
        bmp: Bitmap,
        cx: Float,
        cy: Float,
        cardW: Float,
        cardH: Float,
        radius: Float,
        scale: Float
    ) {
        val left = cx - cardW / 2f
        val top = cy - cardH / 2f
        val rect = RectF(left, top, left + cardW, top + cardH)

        // Two-pass soft ambient shadow
        val outerShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2E000000 }
        val innerShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x42000000 }
        canvas.drawRoundRect(
            RectF(rect.left - 8f * scale, rect.top + 10f * scale, rect.right + 8f * scale, rect.bottom + 24f * scale),
            radius + 6f * scale, radius + 6f * scale, outerShadow
        )
        canvas.drawRoundRect(
            RectF(rect.left, rect.top + 8f * scale, rect.right, rect.bottom + 14f * scale),
            radius, radius, innerShadow
        )

        val save = canvas.save()
        val clip = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        canvas.clipPath(clip)

        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val fitScale = maxOf(cardW / bw.coerceAtLeast(1f), cardH / bh.coerceAtLeast(1f))
        val drawW = bw * fitScale
        val drawH = bh * fitScale
        val dst = RectF(cx - drawW / 2f, cy - drawH / 2f, cx + drawW / 2f, cy + drawH / 2f)
        canvas.drawBitmap(bmp, null, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        canvas.restoreToCount(save)

        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * scale
            color = 0x36FFFFFF
        }
        canvas.drawRoundRect(rect, radius, radius, rim)
    }

    private fun drawVectorEmblem(
        context: Context,
        canvas: Canvas,
        resId: Int,
        cx: Float,
        cy: Float,
        side: Float,
        tint: Int,
        scale: Float
    ) {
        val drawable = try {
            context.getDrawable(resId)?.mutate()
        } catch (_: Exception) {
            null
        } ?: return
        val half = side / 2f
        val left = (cx - half).roundToInt()
        val top = (cy - half).roundToInt()
        val right = (cx + half).roundToInt()
        val bottom = (cy + half).roundToInt()

        // Soft drop shadow pass
        drawable.setTint(0x46000000)
        drawable.setBounds(left, top + (10f * scale).roundToInt(), right, bottom + (10f * scale).roundToInt())
        drawable.draw(canvas)

        drawable.setTint(tint)
        drawable.setBounds(left, top, right, bottom)
        drawable.draw(canvas)
    }

    private fun drawMonogramSquircle(
        canvas: Canvas,
        letter: String,
        cx: Float,
        cy: Float,
        side: Float,
        radius: Float,
        scale: Float
    ) {
        val rect = RectF(cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f)
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x42000000 }
        canvas.drawRoundRect(
            RectF(rect.left, rect.top + 12f * scale, rect.right, rect.bottom + 14f * scale),
            radius, radius, shadowPaint
        )
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF }
        canvas.drawRoundRect(rect, radius, radius, fill)
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * scale
            color = 0x38FFFFFF
        }
        canvas.drawRoundRect(rect, radius, radius, rim)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF5FFFFFF.toInt()
            textAlign = Paint.Align.CENTER
        }
        Theme.configureTextPaint(textPaint, 600, 108f, scale, minPx = 28f)
        canvas.drawText(letter, cx, Theme.centeredBaseline(rect.top, rect.bottom, textPaint), textPaint)
    }

    private fun decodeRawDrawable(context: Context, resId: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeResource(context.resources, resId, opts)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }
}
