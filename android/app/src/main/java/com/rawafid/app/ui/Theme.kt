package com.rawafid.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.rawafid.app.CELLULAR
import com.rawafid.app.R
import com.rawafid.app.ThemeMode
import com.rawafid.app.WIFI
import com.rawafid.app.WIFI2

// Inter + Vazirmatn (OFL): أقرب خط حر إلى خط iPhone
val Face = FontFamily(
    Font(R.font.rawafid_regular, FontWeight.Normal), Font(R.font.rawafid_medium, FontWeight.Medium),
    Font(R.font.rawafid_semibold, FontWeight.SemiBold), Font(R.font.rawafid_bold, FontWeight.Bold),
)

@Immutable
data class Palette(
    val bg: Color, val top: Color, val card: Color, val edge: Color, val sheet: Color, val soft: Color, val ink: Color, val mute: Color, val line: Color, val accent: Color, val onAccent: Color,
    val wifi: Color, val wifi2: Color, val eth: Color, val cell: Color, val warn: Color, val bad: Color, val good: Color,
) {
    fun of(key: String) = when { key == com.rawafid.app.VPN -> accent; key.startsWith(CELLULAR) -> cell; key == WIFI2 -> wifi2; key.startsWith(WIFI) -> wifi; else -> eth }
}

/** لون التمييز: (فاتح، داكن). */
val ACCENTS = listOf(
    Color(0xFF0A7190) to Color(0xFF62D9F5), Color(0xFF0B7F63) to Color(0xFF34D6AE),
    Color(0xFF1B5FC4) to Color(0xFF6CB2FF),
    Color(0xFF6A3FCB) to Color(0xFFB79DFF), Color(0xFFB0325F) to Color(0xFFFF8FB1),
    Color(0xFFA85008) to Color(0xFFFFB26B), Color(0xFF142B4A) to Color(0xFF9DB8DE),
)

fun palette(dark: Boolean, accent: Int, black: Boolean = false): Palette {
    val a = ACCENTS.getOrElse(accent) { ACCENTS[0] }
    return if (dark) Palette(
        if (black) Color.Black else Color(0xFF04060D), if (black) Color.Black else Color(0xFF0D1526), Color(0xFF111927), Color(0x24FFFFFF), if (black) Color(0xFF070A10) else Color(0xFF0A101C),
        Color(0xFF1D2636), Color(0xFFF2F6FB), Color(0xFF9DAABD), Color(0xFF232D3E), a.second, Color(0xFF04121A),
        Color(0xFF5AD7F5), Color(0xFFB98AFF), Color(0xFF5BE49B), Color(0xFFFFB84D), Color(0xFFFFC266), Color(0xFFFF8F98), Color(0xFF5BE49B),
    ) else Palette(
        Color(0xFFEFF3F9), Color(0xFFE3ECF7), Color.White, Color(0x140F1B2D), Color(0xFFF4F6FA),
        Color(0xFFE6EBF3), Color(0xFF0F1B2D), Color(0xFF55627A), Color(0xFFE2E7EF), a.first, Color.White,
        Color(0xFF1693B5), Color(0xFF7C55DD), Color(0xFF17935A), Color(0xFFDD8A0C), Color(0xFF8A5600), Color(0xFFB3261E), Color(0xFF0B7A50),
    )
}

val LocalPalette = staticCompositionLocalOf { palette(false, 0) }
val C: Palette @Composable get() = LocalPalette.current

object T {
    private fun s(size: Int, w: FontWeight, line: Int) = TextStyle(fontFamily = Face, fontWeight = w, fontSize = size.sp, lineHeight = line.sp)
    val large = s(32, FontWeight.Bold, 44)
    val title = s(21, FontWeight.SemiBold, 30)
    val head = s(17, FontWeight.SemiBold, 26)
    val body = s(16, FontWeight.Normal, 25)
    val small = s(14, FontWeight.Normal, 22)
    val label = s(13, FontWeight.Medium, 20)
    val number = s(60, FontWeight.Bold, 68)
}

@Composable
fun RawafidTheme(mode: ThemeMode, accent: Int, black: Boolean = false, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
    val p = palette(dark, accent, black)
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.accent, onPrimary = p.onAccent, background = p.bg, onBackground = p.ink, surface = p.card, onSurface = p.ink,
        surfaceVariant = p.soft, onSurfaceVariant = p.mute, outline = p.mute, outlineVariant = p.line, surfaceContainerLow = p.sheet,
        surfaceContainerHigh = p.card, surfaceContainerHighest = p.soft, surfaceContainer = p.card, error = p.bad,
    )
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(scheme, typography = Typography(bodyLarge = T.body, bodyMedium = T.body, bodySmall = T.small, labelLarge = T.head, titleMedium = T.head), content = content)
    }
}
