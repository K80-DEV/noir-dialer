package dev.k80.noir.dialer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import dev.k80.noir.dialer.R

/** The same palettes as in NOIR for Android. */
enum class Look(val dark: Boolean, val back: Long, val surface: Long, val border: Long, val text: Long, val dim: Long, val accent: Long, val second: Long) {
    NEON(true, 0xFF05070D, 0xFF0B111C, 0xFF1C2B45, 0xFFDFE9F5, 0xFF5F7896, 0xFF00E5FF, 0xFFFF2D95),
    DEN(true, 0xFF1A1A2E, 0xFF16213E, 0xFF0F3460, 0xFFE0E0E0, 0xFF888888, 0xFFE94560, 0xFFE94560),
    EMBER(true, 0xFF1C1310, 0xFF2A1C16, 0xFF4A2C1E, 0xFFF0E0D8, 0xFFA08878, 0xFFFF7849, 0xFFFF7849),
    GOBLIN(true, 0xFF101710, 0xFF1A241A, 0xFF2F4A2F, 0xFFDCE8DC, 0xFF8AA08A, 0xFF7AC74F, 0xFF7AC74F),
    OLED(true, 0xFF000000, 0xFF0A0A0A, 0xFF1E1E1E, 0xFFE6E6E6, 0xFF6E6E6E, 0xFF00E5FF, 0xFFFF2D95),
    DIVA(true, 0xFF031A1D, 0xFF08292D, 0xFF17605F, 0xFFE8FFFB, 0xFF8FC9C3, 0xFF39D9CB, 0xFFFF69AD),
    CYBERPUNK(true, 0xFF120A04, 0xFF1F1208, 0xFF4A2A10, 0xFFFFE8D1, 0xFFB08A68, 0xFFFF6A1A, 0xFFFF9E3D),
    DENDRA(true, 0xFF0D0714, 0xFF170D24, 0xFF33204D, 0xFFECE4F7, 0xFF9C8AB8, 0xFFB967FF, 0xFFFF4FD8),
    PAPER(false, 0xFFF6F1E7, 0xFFFFFDF8, 0xFFD8CDB8, 0xFF2B2620, 0xFF7A6F60, 0xFFB5482E, 0xFFB5482E),
    MOON(false, 0xFFEFEEF6, 0xFFFBFAFE, 0xFFCFCBE0, 0xFF2A2440, 0xFF6F688A, 0xFF6A4FD8, 0xFFA855C8),
}

private val mono = FontFamily(Font(R.font.jetbrains_mono_regular), Font(R.font.jetbrains_mono_bold, FontWeight.Bold))

@Composable
fun NoirTheme(look: Look, content: @Composable () -> Unit) {
    fun on(color: Color) = if (color.luminance() > 0.35f) Color(0xFF05070D) else Color.White
    val back = Color(look.back)
    val surface = Color(look.surface)
    val text = Color(look.text)
    val accent = Color(look.accent)
    val second = Color(look.second)
    val border = Color(look.border)
    // Small grey text and the edges of switches have to be seen in the sun, too.
    val dim = lerp(Color(look.dim), text, 0.3f)
    val edge = lerp(border, text, 0.35f)
    val colors = (if (look.dark) darkColorScheme() else lightColorScheme()).copy(
        primary = accent, onPrimary = on(accent), primaryContainer = border, onPrimaryContainer = text,
        secondary = second, onSecondary = on(second), secondaryContainer = border, onSecondaryContainer = text,
        background = back, onBackground = text, surface = back, onSurface = text, surfaceVariant = surface, onSurfaceVariant = dim,
        surfaceContainer = surface, surfaceContainerLow = surface, surfaceContainerHigh = surface, surfaceContainerHighest = border, surfaceContainerLowest = back,
        outline = edge, outlineVariant = border, surfaceTint = accent,
    )
    val plain = Typography()
    MaterialTheme(colors, typography = plain.copy(
        displayMedium = plain.displayMedium.copy(fontFamily = mono), headlineMedium = plain.headlineMedium.copy(fontFamily = mono),
        headlineSmall = plain.headlineSmall.copy(fontFamily = mono), titleLarge = plain.titleLarge.copy(fontFamily = mono),
        titleMedium = plain.titleMedium.copy(fontFamily = mono), labelLarge = plain.labelLarge.copy(fontFamily = mono),
    ), content = content)
}
