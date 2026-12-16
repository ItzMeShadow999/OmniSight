package dev.shadow.omnisight

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Accent = Color(0xFF9D7CFF)
val Danger = Color(0xFFE5486D)
private val Ink = Color(0xFFF2F0FA)
private val InkDim = Color(0xFFA9A6BA)
private val Bg = Color(0xFF0B0B0F)
private val CardBg = Color(0xFF15151C)

// 4 sizes (24/16/14/12), 2 weights (Normal/SemiBold)
@Composable
fun OmniTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent, secondary = Danger, background = Bg, surface = CardBg,
            onSurface = Ink, onBackground = Ink, onSurfaceVariant = InkDim,
            onPrimary = Color(0xFF14102A),
            outline = Accent.copy(alpha = .2f), outlineVariant = Accent.copy(alpha = .08f)
        ),
        typography = Typography(
            titleLarge = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
            bodyLarge = TextStyle(fontSize = 16.sp),
            bodyMedium = TextStyle(fontSize = 14.sp),
            bodySmall = TextStyle(fontSize = 12.sp),
            labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        ),
        shapes = Shapes(extraSmall = RoundedCornerShape(16.dp), small = RoundedCornerShape(12.dp)),
        content = content
    )
}

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    val border = BorderStroke(1.dp, Accent.copy(alpha = .08f))
    val m = modifier.fillMaxWidth()
    if (onClick == null) Surface(m, shape = shape, color = MaterialTheme.colorScheme.surface, border = border) {
        Column(Modifier.padding(16.dp), content = content)
    } else Surface(onClick, m, shape = shape, color = MaterialTheme.colorScheme.surface, border = border) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun Dim(t: String, modifier: Modifier = Modifier) =
    Text(t, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier, hot: Boolean = false) {
    Surface(
        modifier, shape = RoundedCornerShape(24.dp),
        color = if (hot) Accent.copy(alpha = .12f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, Accent.copy(alpha = if (hot) .3f else .08f))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, color = if (hot) Accent else MaterialTheme.colorScheme.onSurface)
            Dim(label)
        }
    }
}

@Composable
fun Pill(t: String) = Surface(shape = RoundedCornerShape(50), color = Accent.copy(alpha = .14f)) {
    Text(t, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), color = Accent, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
