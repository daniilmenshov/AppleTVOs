package dev.kinotv.launcher.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import dev.kinotv.launcher.R
import kotlin.math.roundToInt

object Theme {
    const val WINDOW_BG = 0xFF090F19.toInt()
    const val NIGHT = 0xFF14151B.toInt()
    const val WHITE = 0xFFF7F9FD.toInt()
    const val BLUE = 0xFF1767C9.toInt()
    const val GRAY = 0xFF484E64.toInt()
    const val OCEAN = 0xFF096773.toInt()
    const val PINK = 0xFF8F3267.toInt()
    const val PURPLE = 0xFF5C3BA6.toInt()
    const val GOLD = 0xFFDFB040.toInt()
    const val BUTTON = 0xFF414859.toInt()
    const val BUTTON_FOCUSED = 0xFFF2F6FC.toInt()
    const val GLASS_SOLID = 0xD9192233.toInt() // 85% opacity #192233
    const val GLASS_HIGH_CONTRAST = 0xF2192233.toInt() // 95% opacity
    const val BACKGROUND = 0xFF132743.toInt()
    const val TEXT_PRIMARY = 0xFFF8FAFF.toInt()
    const val TEXT_SECONDARY = 0xFFD4DCEF.toInt()
    const val TEXT_ON_LIGHT = 0xFF101728.toInt()
    const val FOCUS_STROKE = 0xFFF6FBFF.toInt()
    const val GLASS_TOP_HIGHLIGHT = 0x47FFFFFF // 28%
    const val GLASS_BOTTOM_HIGHLIGHT = 0x17FFFFFF // 9%
    const val GLASS_BORDER = 0x48FFFFFF
    const val MODAL_SCRIM = 0x80000000.toInt() // #000000 alpha 0.50
    const val SHADOW_COLOR = 0x59000000 // #000000 alpha 0.35

    const val LINE_HEIGHT_MULTIPLIER = 1.16f

    data class AvatarPalette(val top: Int, val bottom: Int)

    private val avatarPalettes = listOf(
        AvatarPalette(0xFFFFD2DF.toInt(), 0xFFF7AFC5.toInt()), // Soft rose
        AvatarPalette(0xFFD5EDF7.toInt(), 0xFFA8D6E8.toInt()), // Clear sky
        AvatarPalette(0xFFDDF2D8.toInt(), 0xFFB5DCA9.toInt()), // Spring green
        AvatarPalette(0xFFFFE9B8.toInt(), 0xFFF7CC81.toInt()), // Warm apricot
        AvatarPalette(0xFFE0E4FF.toInt(), 0xFFBBC3F4.toInt()), // Lavender blue
        AvatarPalette(0xFFF4D9EE.toInt(), 0xFFDEB5D6.toInt())  // Soft lilac
    )

    private val monogramPalettes = listOf(
        AvatarPalette(0xFF5CA8F8.toInt(), 0xFF2872D8.toInt()), // Sky blue
        AvatarPalette(0xFFFF7AA8.toInt(), 0xFFD94078.toInt()), // Rose pink
        AvatarPalette(0xFF8B78F6.toInt(), 0xFF5844C8.toInt()), // Violet indigo
        AvatarPalette(0xFF4AD395.toInt(), 0xFF1F9A64.toInt()), // Emerald mint
        AvatarPalette(0xFFFFBA59.toInt(), 0xFFE37E20.toInt()), // Warm amber
        AvatarPalette(0xFF8FA0B5.toInt(), 0xFF56677D.toInt())  // Cool slate
    )

    fun avatarPalette(index: Int): AvatarPalette {
        val safe = ((index % avatarPalettes.size) + avatarPalettes.size) % avatarPalettes.size
        return avatarPalettes[safe]
    }

    fun monogramPalette(index: Int): AvatarPalette {
        val safe = ((index % monogramPalettes.size) + monogramPalettes.size) % monogramPalettes.size
        return monogramPalettes[safe]
    }

    /** Stable artwork and palette assignment that follows a profile across sorting and layouts. */
    fun avatarVariant(profileId: String, profileIds: Collection<String> = listOf(profileId)): Int {
        // Keep assignments stable when list order changes and ensure the default "home" profile
        // always receives slot 0 (Daniil's personal Memoji).
        val ordered = (profileIds + profileId).distinct().sorted()
        val assigned = HashMap<String, Int>(ordered.size)
        val used = BooleanArray(avatarPalettes.size)
        if (dev.kinotv.core.model.Layout.DEFAULT_PROFILE_ID in ordered) {
            assigned[dev.kinotv.core.model.Layout.DEFAULT_PROFILE_ID] = 0
            used[0] = true
        }
        for (id in ordered) {
            if (id in assigned) continue
            // String.hashCode is specified by the JVM and remains stable between launches.
            var slot = (id.hashCode() and Int.MAX_VALUE) % avatarPalettes.size
            if (used.all { it }) return slot // Layout currently caps this set at six profiles.
            while (used[slot]) slot = (slot + 1) % avatarPalettes.size
            used[slot] = true
            assigned[id] = slot
        }
        return assigned[profileId] ?: 0
    }

    fun avatarPalette(profileId: String, profileIds: Collection<String> = listOf(profileId)): AvatarPalette =
        avatarPalette(avatarVariant(profileId, profileIds))

    private val fallbackRegular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val fallbackMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val fallbackBold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    @Volatile private var typefaceRegular: Typeface = fallbackRegular
    @Volatile private var typefaceMedium: Typeface = fallbackMedium
    @Volatile private var typefaceSemiBold: Typeface = fallbackBold
    @Volatile private var typefaceBold: Typeface = fallbackBold
    @Volatile var isInterLoaded: Boolean = false
        private set
    @Volatile var activeCustomFontName: String? = null
        private set

    fun init(context: Context) {
        if (isInterLoaded) return
        reloadFonts(context)
    }

    /**
     * Reloads built-in Inter weights and applies any locally installed custom font set
     * from [FontStorage] (e.g. user-supplied SF Pro on Fire TV).
     */
    fun reloadFonts(context: Context) {
        val appCtx = context.applicationContext ?: context
        val res = appCtx.resources
        try {
            val reg = res.getFont(R.font.inter_regular)
            val med = res.getFont(R.font.inter_medium)
            val semi = res.getFont(R.font.inter_semibold)
            val bold = res.getFont(R.font.inter_bold)
            typefaceRegular = reg
            typefaceMedium = med
            typefaceSemiBold = semi
            typefaceBold = bold
            isInterLoaded = true
        } catch (_: Throwable) {
            typefaceRegular = fallbackRegular
            typefaceMedium = fallbackMedium
            typefaceSemiBold = fallbackBold
            typefaceBold = fallbackBold
            isInterLoaded = false
        }
        val custom = try {
            dev.kinotv.launcher.storage.FontStorage.loadCustomFontSet(appCtx)
        } catch (_: Throwable) {
            null
        }
        if (custom != null) {
            typefaceRegular = custom.regular
            typefaceMedium = custom.medium
            typefaceSemiBold = custom.semibold
            typefaceBold = custom.bold
            activeCustomFontName = custom.displayName
        } else {
            activeCustomFontName = null
        }
    }

    fun typeface(weight: Int): Typeface = when {
        weight >= 700 -> typefaceBold
        weight >= 600 -> typefaceSemiBold
        weight >= 500 -> typefaceMedium
        else -> typefaceRegular
    }

    fun letterSpacingFor(textSizeVirtual: Float): Float = when {
        textSizeVirtual >= 44f -> -0.018f
        textSizeVirtual >= 24f -> -0.010f
        else -> 0f
    }

    fun configureTextPaint(
        paint: Paint,
        weight: Int,
        textSizeVirtual: Float,
        stageScale: Float,
        tabularNums: Boolean = false,
        minPx: Float = 8f,
        clockStyle: Boolean = false
    ) {
        paint.typeface = typeface(weight)
        paint.textSize = (textSizeVirtual * stageScale).coerceAtLeast(minPx)
        if (clockStyle) {
            paint.letterSpacing = if (textSizeVirtual >= 80f) -0.025f else -0.015f
            paint.fontFeatureSettings = "case"
        } else {
            paint.letterSpacing = letterSpacingFor(textSizeVirtual)
            paint.fontFeatureSettings = if (tabularNums) "tnum" else null
        }
    }

    fun styleColor(key: String): Int = when (key) {
        "night" -> NIGHT
        "white" -> WHITE
        "blue" -> BLUE
        "gray" -> GRAY
        "ocean" -> OCEAN
        "pink" -> PINK
        "purple" -> PURPLE
        "gold" -> GOLD
        "button" -> BUTTON
        "glass" -> GLASS_SOLID
        "background" -> BACKGROUND
        else -> GRAY
    }

    fun isLightColor(color: Int): Boolean {
        val r = Color.red(color) / 255.0
        val g = Color.green(color) / 255.0
        val b = Color.blue(color) / 255.0
        val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return luminance > 0.6
    }

    fun textColorForBackground(bgColor: Int): Int =
        if (isLightColor(bgColor)) TEXT_ON_LIGHT else TEXT_PRIMARY

    fun lineHeightPx(textPx: Float): Int = (LINE_HEIGHT_MULTIPLIER * textPx).roundToInt()

    /**
     * Exact baseline formula from SPEC §4: baseline = round(y + h/2 - (ascent + descent)/2)
     */
    fun centeredBaseline(y: Float, h: Float, paint: Paint): Float {
        val fm = paint.fontMetrics
        return (y + h / 2f - (fm.ascent + fm.descent) / 2f).roundToInt().toFloat()
    }

    fun glassTintForLuminance(luminance: Float): Int {
        // #0B1A2B at 19–43% opacity based on background luminance, with extra contrast on bright backdrops
        val lum = luminance.coerceIn(0f, 1f)
        var alphaFrac = 0.19f + lum * 0.24f
        if (lum > 0.65f) {
            alphaFrac = (alphaFrac + (lum - 0.65f) * 0.48f).coerceAtMost(0.62f)
        }
        val alpha = (alphaFrac * 255f).roundToInt().coerceIn(0, 255)
        return Color.argb(alpha, 0x0B, 0x1A, 0x2B)
    }

    /**
     * Deterministic end-ellipsis truncation measured directly via [paint.measureText].
     * Avoids Android API 28 / Robolectric TextUtils.ellipsize discrepancies with centered text.
     */
    fun ellipsizeText(text: String, paint: Paint, maxWidth: Float): String {
        if (text.isEmpty() || maxWidth <= 0f) return ""
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        val ellW = paint.measureText(ellipsis)
        if (ellW >= maxWidth) return ellipsis
        val avail = maxWidth - ellW
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (paint.measureText(text, 0, mid) <= avail) lo = mid else hi = mid - 1
        }
        return text.substring(0, lo).trimEnd() + ellipsis
    }
}
