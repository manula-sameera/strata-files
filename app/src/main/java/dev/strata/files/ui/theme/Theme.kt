package dev.strata.files.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.strata.files.data.ThemeMode
import dev.strata.files.vfs.FileCategory

/** Seed palettes the user can pick when dynamic colour is off. Index 0 is the Strata slate blue. */
object AccentColors {
    data class Accent(val name: String, val light: ColorScheme, val dark: ColorScheme)

    val all: List<Accent> = listOf(
        Accent(
            "Slate",
            lightColorScheme(
                primary = Color(0xFF3A5F90), onPrimary = Color.White,
                primaryContainer = Color(0xFFD3E4FF), onPrimaryContainer = Color(0xFF001C38),
                secondary = Color(0xFF545F71), secondaryContainer = Color(0xFFD8E3F8), onSecondaryContainer = Color(0xFF111C2B),
                tertiary = Color(0xFF6E5676), tertiaryContainer = Color(0xFFF7D8FF),
                surface = Color(0xFFF8F9FF), onSurface = Color(0xFF191C20), onSurfaceVariant = Color(0xFF43474E),
                surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF2F3FA),
                surfaceContainer = Color(0xFFECEEF4), surfaceContainerHigh = Color(0xFFE7E8EE),
                surfaceContainerHighest = Color(0xFFE1E2E8),
                outline = Color(0xFF74777F), outlineVariant = Color(0xFFC4C6CF),
                inverseSurface = Color(0xFF2E3036), inverseOnSurface = Color(0xFFEFF0F7),
                error = Color(0xFFBA1A1A), errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
            ),
            darkColorScheme(
                primary = Color(0xFFA4C9FF), onPrimary = Color(0xFF00315C),
                primaryContainer = Color(0xFF204876), onPrimaryContainer = Color(0xFFD3E4FF),
                secondary = Color(0xFFBCC7DB), secondaryContainer = Color(0xFF3C4758), onSecondaryContainer = Color(0xFFD8E3F8),
                tertiary = Color(0xFFDABDE2), tertiaryContainer = Color(0xFF553F5D),
                surface = Color(0xFF111318), onSurface = Color(0xFFE1E2E8), onSurfaceVariant = Color(0xFFC4C6CF),
                surfaceContainerLowest = Color(0xFF0C0E13), surfaceContainerLow = Color(0xFF191C20),
                surfaceContainer = Color(0xFF1D2024), surfaceContainerHigh = Color(0xFF282A2F),
                surfaceContainerHighest = Color(0xFF33353A),
                outline = Color(0xFF8E9099), outlineVariant = Color(0xFF43474E),
                inverseSurface = Color(0xFFE1E2E8), inverseOnSurface = Color(0xFF2E3036),
            ),
        ),
        Accent(
            "Fern",
            lightColorScheme(
                primary = Color(0xFF3B6939), primaryContainer = Color(0xFFBCF0B4), onPrimaryContainer = Color(0xFF002204),
                secondaryContainer = Color(0xFFD7E8CD), surface = Color(0xFFF8FBF1),
                surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF2F5EB),
                surfaceContainer = Color(0xFFECEFE6), surfaceContainerHigh = Color(0xFFE6E9E0),
            ),
            darkColorScheme(
                primary = Color(0xFFA1D39A), onPrimary = Color(0xFF0A390F),
                primaryContainer = Color(0xFF235024), onPrimaryContainer = Color(0xFFBCF0B4),
                surface = Color(0xFF10140F), surfaceContainer = Color(0xFF1C201B), surfaceContainerLow = Color(0xFF181D17),
            ),
        ),
        Accent(
            "Ember",
            lightColorScheme(
                primary = Color(0xFF8F4C33), primaryContainer = Color(0xFFFFDBCF), onPrimaryContainer = Color(0xFF380D00),
                secondaryContainer = Color(0xFFFFDBCF), surface = Color(0xFFFFF8F6),
                surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFFF1ED),
                surfaceContainer = Color(0xFFFCEAE5), surfaceContainerHigh = Color(0xFFF7E4DF),
            ),
            darkColorScheme(
                primary = Color(0xFFFFB59B), onPrimary = Color(0xFF55200A),
                primaryContainer = Color(0xFF72351E), onPrimaryContainer = Color(0xFFFFDBCF),
                surface = Color(0xFF1A110E), surfaceContainer = Color(0xFF271D1A), surfaceContainerLow = Color(0xFF231915),
            ),
        ),
        Accent(
            "Orchid",
            lightColorScheme(
                primary = Color(0xFF7A4E7F), primaryContainer = Color(0xFFFFD6FE), onPrimaryContainer = Color(0xFF310937),
                secondaryContainer = Color(0xFFF7DAF5), surface = Color(0xFFFFF7FA),
                surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFAF0F5),
                surfaceContainer = Color(0xFFF4EAEF), surfaceContainerHigh = Color(0xFFEEE4E9),
            ),
            darkColorScheme(
                primary = Color(0xFFE9B4EC), onPrimary = Color(0xFF47204E),
                primaryContainer = Color(0xFF603766), onPrimaryContainer = Color(0xFFFFD6FE),
                surface = Color(0xFF171216), surfaceContainer = Color(0xFF241E22), surfaceContainerLow = Color(0xFF1F1A1E),
            ),
        ),
    )
}

/** Tonal tile colours per file type, from the design canvas. Same in light and dark except brightness. */
@Immutable
data class TypeTint(val container: Color, val content: Color)

@Immutable
class TypeTints(private val map: Map<FileCategory, TypeTint>) {
    operator fun get(c: FileCategory): TypeTint = map[c] ?: map.getValue(FileCategory.OTHER)

    /** Folders follow the colour scheme (Material You / dynamic colour) instead of a fixed blue. */
    fun withFolder(tint: TypeTint) = TypeTints(map + (FileCategory.FOLDER to tint))
}

private val LightTints = TypeTints(
    mapOf(
        FileCategory.FOLDER to TypeTint(Color(0xFFD3E4FF), Color(0xFF3A5F90)),
        FileCategory.IMAGE to TypeTint(Color(0xFFF7D8FF), Color(0xFF6E5676)),
        FileCategory.AUDIO to TypeTint(Color(0xFFFFDBCB), Color(0xFF7A4A33)),
        FileCategory.VIDEO to TypeTint(Color(0xFFFFD9E2), Color(0xFF7D2E47)),
        FileCategory.ARCHIVE to TypeTint(Color(0xFFE6E2C8), Color(0xFF5B5A3A)),
        FileCategory.APK to TypeTint(Color(0xFFC8EBD6), Color(0xFF2D5B41)),
        FileCategory.PDF to TypeTint(Color(0xFFFFDAD6), Color(0xFF8C1D18)),
        FileCategory.DOCUMENT to TypeTint(Color(0xFFD8E3F8), Color(0xFF3E4758)),
        FileCategory.TEXT to TypeTint(Color(0xFFD8E3F8), Color(0xFF3E4758)),
        FileCategory.CODE to TypeTint(Color(0xFFDCE5D9), Color(0xFF3F4A3E)),
        FileCategory.OTHER to TypeTint(Color(0xFFE1E2E8), Color(0xFF43474E)),
    ),
)

private val DarkTints = TypeTints(
    mapOf(
        FileCategory.FOLDER to TypeTint(Color(0xFF204876), Color(0xFFD3E4FF)),
        FileCategory.IMAGE to TypeTint(Color(0xFF553F5D), Color(0xFFF7D8FF)),
        FileCategory.AUDIO to TypeTint(Color(0xFF5F3420), Color(0xFFFFDBCB)),
        FileCategory.VIDEO to TypeTint(Color(0xFF631731), Color(0xFFFFD9E2)),
        FileCategory.ARCHIVE to TypeTint(Color(0xFF444325), Color(0xFFE6E2C8)),
        FileCategory.APK to TypeTint(Color(0xFF15432B), Color(0xFFC8EBD6)),
        FileCategory.PDF to TypeTint(Color(0xFF73332D), Color(0xFFFFDAD6)),
        FileCategory.DOCUMENT to TypeTint(Color(0xFF3C4758), Color(0xFFD8E3F8)),
        FileCategory.TEXT to TypeTint(Color(0xFF3C4758), Color(0xFFD8E3F8)),
        FileCategory.CODE to TypeTint(Color(0xFF3F4A3E), Color(0xFFDCE5D9)),
        FileCategory.OTHER to TypeTint(Color(0xFF33353A), Color(0xFFC4C6CF)),
    ),
)

val LocalTypeTints = staticCompositionLocalOf { LightTints }

/** Colour label swatches ([dev.strata.files.data.LabelColor] order), tuned for light and dark surfaces. */
@Immutable
class LabelTints(val colors: List<Color>) {
    operator fun get(c: dev.strata.files.data.LabelColor): Color = colors[c.ordinal]
}

private val LightLabels = LabelTints(listOf(Color(0xFFBA1A1A), Color(0xFFB75B00), Color(0xFF8F7A00), Color(0xFF2D7A46), Color(0xFF3A5F90), Color(0xFF7B4E9C), Color(0xFF74777F)))
private val DarkLabels = LabelTints(listOf(Color(0xFFFFB4AB), Color(0xFFFFB77C), Color(0xFFE5CB4E), Color(0xFF8FD6A2), Color(0xFFA4C9FE), Color(0xFFE0B6FF), Color(0xFFC4C6CF)))

val LocalLabelTints = staticCompositionLocalOf { LightLabels }

/** The star of favourites. */
val LocalFavouriteTint = staticCompositionLocalOf { Color(0xFFB75B00) }

private val StrataShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun StrataTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    dynamic: Boolean = true,
    accent: Int = 0,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme = when {
        dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        else -> AccentColors.all.getOrElse(accent) { AccentColors.all[0] }.let { if (dark) it.dark else it.light }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalTypeTints provides androidx.compose.runtime.remember(dark, scheme) {
            (if (dark) DarkTints else LightTints).withFolder(TypeTint(scheme.primaryContainer, scheme.onPrimaryContainer))
        },
        LocalLabelTints provides if (dark) DarkLabels else LightLabels,
        LocalFavouriteTint provides if (dark) Color(0xFFFFB77C) else Color(0xFFB75B00),
    ) {
        MaterialTheme(colorScheme = scheme, shapes = StrataShapes, content = content)
    }
}
