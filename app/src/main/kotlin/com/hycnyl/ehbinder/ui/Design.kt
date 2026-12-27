// Theme and motion selection adapted from Revived's Theme.kt (d47ea5ba).
package com.hycnyl.ehbinder.ui

import android.os.Build
import android.text.format.Formatter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hycnyl.ehbinder.data.PreferencesState

@Composable
fun t(zh: String, en: String) = if (LocalConfiguration.current.locales[0].language == "zh") zh else en

@Composable
fun bytes(n: Long): String = if (n < 0) "—" else Formatter.formatShortFileSize(LocalContext.current, n)

private val light = lightColorScheme(
    primary = Color(0xFF006B58), onPrimary = Color.White,
    primaryContainer = Color(0xFFADF3DB), onPrimaryContainer = Color(0xFF00382C),
    secondary = Color(0xFF476459), secondaryContainer = Color(0xFFD2EDE1),
    onSecondaryContainer = Color(0xFF143D31), tertiary = Color(0xFF925035),
    tertiaryContainer = Color(0xFFFFDBC9), onTertiaryContainer = Color(0xFF56220B),
    background = Color(0xFFF6FBF7), surface = Color(0xFFF6FBF7), surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFEFF6F1), surfaceContainer = Color(0xFFE8F1EB),
    surfaceContainerHigh = Color(0xFFE2EDE6), surfaceContainerHighest = Color(0xFFDCE8E1),
    onSurface = Color(0xFF14201B), onBackground = Color(0xFF14201B),
    onSurfaceVariant = Color(0xFF41504A), outlineVariant = Color(0xFFBDCEC4), outline = Color(0xFF6F7E77),
)
private val dark = darkColorScheme(
    primary = Color(0xFF90DCC5), onPrimary = Color(0xFF00382C),
    primaryContainer = Color(0xFF0C5243), onPrimaryContainer = Color(0xFFADF3DB),
    secondary = Color(0xFFBAD1C6), secondaryContainer = Color(0xFF284C41),
    onSecondaryContainer = Color(0xFFD2EDE1), tertiary = Color(0xFFFFB596),
    tertiaryContainer = Color(0xFF743D23), onTertiaryContainer = Color(0xFFFFDBC9),
    background = Color(0xFF0E1512), surface = Color(0xFF0E1512), surfaceContainerLowest = Color(0xFF09110E),
    surfaceContainerLow = Color(0xFF161F1C), surfaceContainer = Color(0xFF1C2622),
    surfaceContainerHigh = Color(0xFF25302C), surfaceContainerHighest = Color(0xFF303B37),
    onSurface = Color(0xFFDEE9E2), onBackground = Color(0xFFDEE9E2),
    onSurfaceVariant = Color(0xFFC1CEC7), outlineVariant = Color(0xFF414E47), outline = Color(0xFF89948E),
)
object BinderMotion : MotionScheme by MotionScheme.expressive() {
    override fun <T> defaultSpatialSpec() = spring<T>(dampingRatio = 1f, stiffness = 400f)
    override fun <T> fastSpatialSpec() = spring<T>(dampingRatio = 1f, stiffness = 550f)
}
@Composable
fun BinderTheme(prefs: PreferencesState, content: @Composable () -> Unit) {
    val night = when (prefs.theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val context = LocalContext.current
    val view = androidx.compose.ui.platform.LocalView.current
    SideEffect {
        val window = (context as? android.app.Activity)?.window
        if (window != null) {
            val bars = androidx.core.view.WindowCompat.getInsetsController(window,view)
            bars.isAppearanceLightStatusBars = !night
            bars.isAppearanceLightNavigationBars = !night
        }
    }
    val colors = if (prefs.dynamic && Build.VERSION.SDK_INT >= 31) {
        if (night) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (night) dark else light
    MaterialTheme(colorScheme = colors, motionScheme = BinderMotion, content = content)
}

@Composable
fun Tool(icon: ImageVector, label: String, enabled: Boolean = true, click: () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        IconButton(onClick = click, enabled = enabled) { Icon(icon, label) }
    }
}

@Composable
fun BadgeIcon(icon: ImageVector, modifier: Modifier = Modifier) {
    Surface(modifier.size(44.dp), shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(22.dp)) }
    }
}

@Composable
fun Header(title: String, subtitle: String? = null, action: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 14.dp, top = 14.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        action()
    }
}

@Composable
fun SectionTitle(label: String) {
    Text(label, modifier = Modifier.padding(start = 8.dp, top = 14.dp, bottom = 6.dp),
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold)
}

@Composable
fun BookArt(batch: Boolean = false, compact: Boolean = false) {
    val c = MaterialTheme.colorScheme
    Canvas(if (compact) Modifier.size(126.dp, 91.dp) else Modifier.size(196.dp, 142.dp)) {
        scale(size.width / 196f, size.height / 142f, pivot = Offset.Zero) {
            drawCircle(c.secondaryContainer.copy(alpha = .55f), 68f, Offset(98f,70f))
            drawOval(c.onSurface.copy(.1f), Offset(21f,120f), Size(156f,12f))
            fun star(x: Float,y: Float,r: Float) {
                drawPath(Path().apply {
                    moveTo(x,y-r); quadraticTo(x+1,y-1,x+r,y); quadraticTo(x+1,y+1,x,y+r)
                    quadraticTo(x-1,y+1,x-r,y); quadraticTo(x-1,y-1,x,y-r); close()
                }, c.tertiary)
            }
            star(28f,49f,8f); star(166f,87f,7f); star(154f,18f,4f)
            fun book(x: Float, y: Float, width: Float, ink: Color, cover: Color) {
                drawRoundRect(ink, Offset(x,y), Size(width,26f), CornerRadius(10f))
                drawRect(ink, Offset(x+width-9f,y), Size(9f,26f))
                drawRoundRect(cover, Offset(x+6f,y+4f),Size(width-7f,18f),CornerRadius(7f))
                drawRect(cover, Offset(x+width-8f,y+4f),Size(8f,18f))
                for (i in 0..1) drawLine(ink.copy(.38f), Offset(x+16f,y+10f+i*6),Offset(x+width-4f,y+10f+i*6),1f)
            }
            book(38f,98f,116f,c.primary,c.surface)
            book(50f,72f,110f,c.tertiary,c.tertiaryContainer)
            drawPath(Path().apply {
                moveTo(126f,82f); lineTo(141f,82f); lineTo(141f,111f); lineTo(133.5f,105f); lineTo(126f,111f); close()
            }, c.tertiary)
            rotate(-10f, Offset(91f,52f)) { book(31f,40f,116f,c.secondary,c.secondaryContainer) }
            val center = Offset(125f,38f)
            drawCircle(c.primaryContainer,27f,center)
            drawCircle(c.onPrimaryContainer,27f,center,style = Stroke(2f))
            val stroke = Stroke(4f,cap=StrokeCap.Round,join=StrokeJoin.Round)
            if (batch) {
                drawPath(Path().apply { moveTo(113f,38f); lineTo(122f,47f); lineTo(138f,29f) }, c.onPrimaryContainer,style=stroke)
            } else {
                drawLine(c.onPrimaryContainer,Offset(125f,24f),Offset(125f,46f),4f,StrokeCap.Round)
                drawPath(Path().apply { moveTo(116f,38f); lineTo(125f,47f); lineTo(134f,38f) }, c.onPrimaryContainer,style=stroke)
                drawLine(c.onPrimaryContainer,Offset(114f,52f),Offset(136f,52f),3f,StrokeCap.Round)
            }
        }
    }
}
