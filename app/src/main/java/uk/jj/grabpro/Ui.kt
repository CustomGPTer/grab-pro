package uk.jj.grabpro

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.verticalScroll

/** The gold "PRO" mark. */
@Composable
fun ProBadge(modifier: Modifier = Modifier, small: Boolean = false) {
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(Brand.goldGradient)
            .padding(horizontal = if (small) 6.dp else 8.dp, vertical = if (small) 1.dp else 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "PRO", color = Color(0xFF2A1600), fontFamily = Manrope, fontWeight = FontWeight.ExtraBold,
            fontSize = if (small) 9.sp else 11.sp, letterSpacing = 1.2.sp,
        )
    }
}

/** The "Grab Pro" word mark used on screens. */
@Composable
fun WordMark(modifier: Modifier = Modifier, size: Int = 24) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text("Grab", style = MaterialTheme.typography.titleLarge.copy(fontSize = size.sp), color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.width(6.dp))
        ProBadge()
    }
}

/** A raised card with a soft hairline edge. */
@Composable
fun ProCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    shape: Shape = RoundedCornerShape(22.dp),
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    edge: Color = LocalPro.current.hairline,
    padding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val border = BorderStroke(1.dp, edge)
    if (onClick != null) Surface(onClick = onClick, modifier = modifier, shape = shape, color = color, border = border) {
        Column(Modifier.padding(padding), content = content)
    } else Surface(modifier = modifier, shape = shape, color = color, border = border) {
        Column(Modifier.padding(padding), content = content)
    }
}

/** A rounded tile holding an icon, tinted with a colour and a soft wash of the same colour behind it. */
@Composable
fun IconTile(icon: Int, tint: Color, modifier: Modifier = Modifier, size: Dp = 40.dp, iconSize: Dp = 22.dp) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.32f)).background(tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(iconSize))
    }
}

/** The main action: a red gradient pill. */
@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, icon: Int? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .heightIn(min = 50.dp)
            .clip(shape)
            .background(if (enabled) Brand.redGradient else Brush.linearGradient(listOf(Color(0x33888888), Color(0x33888888))))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (icon != null) {
                Icon(painterResource(icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
            }
            Text(text, color = if (enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge, fontSize = 15.sp)
        }
    }
}

/** A quieter action: tinted pill. */
@Composable
fun SoftButton(text: String, modifier: Modifier = Modifier, icon: Int? = null, tint: Color = MaterialTheme.colorScheme.primary, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 44.dp), shape = RoundedCornerShape(50),
        color = tint.copy(alpha = if (enabled) 0.13f else 0.06f),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (icon != null) {
                Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, color = if (enabled) tint else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** A small round icon button with a soft background. */
@Composable
fun RoundIcon(icon: Int, description: String, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurface, background: Color = MaterialTheme.colorScheme.surfaceContainerHigh, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.size(40.dp), shape = CircleShape, color = background) {
        Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = description, tint = tint, modifier = Modifier.size(20.dp))
        }
    }
}

/** A labelled selectable pill used for filters and choices. */
@Composable
fun Pill(text: String, selected: Boolean, modifier: Modifier = Modifier, icon: Int? = null, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, modifier = modifier.height(36.dp), shape = RoundedCornerShape(50),
        color = if (selected) c.primary else c.surfaceContainerHigh,
        border = if (selected) null else BorderStroke(1.dp, LocalPro.current.hairline),
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(painterResource(icon), null, tint = if (selected) c.onPrimary else c.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge, color = if (selected) c.onPrimary else c.onSurface, maxLines = 1)
        }
    }
}

/** Section title with an optional action on the right. */
@Composable
fun SectionTitle(title: String, modifier: Modifier = Modifier, action: (@Composable RowScope.() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.4.sp, modifier = Modifier.weight(1f))
        action?.invoke(this)
    }
}

/**
 * A rounded progress bar in Grab red. Below 0 = not known yet: a soft light runs along it instead.
 * [muted] draws it grey (paused).
 */
@Composable
fun ProgressLine(progress: Float, modifier: Modifier = Modifier, muted: Boolean = false, height: Dp = 6.dp) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val known = progress >= 0f
    val sweep = if (!known) {
        val t = rememberInfiniteTransition(label = "progress")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart), label = "sweep").value
    } else 0f
    val fill: Brush = if (muted) Brush.linearGradient(listOf(Color(0xFF8A8A94), Color(0xFF6E6E78))) else Brand.redGradient
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2, size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        if (known) {
            val w = size.width * (progress / 100f).coerceIn(0f, 1f)
            if (w > 0f) drawRoundRect(fill, size = Size(w.coerceAtLeast(size.height), size.height), cornerRadius = r)
        } else {
            val seg = size.width * 0.32f
            val x = -seg + (size.width + seg) * sweep
            val left = x.coerceAtLeast(0f)
            val right = (x + seg).coerceAtMost(size.width)
            if (right > left) drawRoundRect(fill, topLeft = Offset(left, 0f), size = Size(right - left, size.height), cornerRadius = r)
        }
    }
}

/** A thin message bar shown above content: an icon, a line of text, an optional action and close. */
@Composable
fun NoticeBar(
    icon: Int,
    text: String,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.secondary,
    action: String? = null,
    onAction: () -> Unit = {},
    onClose: (() -> Unit)? = null,
) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = tint.copy(alpha = 0.12f), border = BorderStroke(1.dp, tint.copy(alpha = 0.25f))) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), null, tint = tint, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 6.dp))
            if (action != null) Text(
                action, style = MaterialTheme.typography.labelLarge, color = tint,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onAction).padding(horizontal = 10.dp, vertical = 8.dp),
            )
            if (onClose != null) IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                Icon(painterResource(R.drawable.ic_close), "Close this message", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/**
 * Shown in place of an empty list: an icon in a soft glow, a title, a line of help and an optional action.
 * [scroll] when it isn't inside a list, so its button can be reached on a short screen.
 */
@Composable
fun EmptyState(title: String, body: String, icon: Int = R.drawable.ic_download, action: String? = null, scroll: Boolean = false, onAction: () -> Unit = {}) {
    val red = MaterialTheme.colorScheme.primary
    Column((if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier).fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(120.dp)) {
            Canvas(Modifier.size(120.dp)) {
                drawCircle(Brush.radialGradient(listOf(red.copy(alpha = 0.22f), Color.Transparent)), radius = size.minDimension / 2)
            }
            Box(
                Modifier.size(68.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .border(1.dp, LocalPro.current.hairline, RoundedCornerShape(22.dp)),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(icon), null, tint = red, modifier = Modifier.size(30.dp)) }
        }
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(20.dp))
            PrimaryButton(action, onClick = onAction)
        }
    }
}

/** One line of a list: icon tile, title, subtitle and anything on the right. */
@Composable
fun ListRow(
    title: String,
    subtitle: String? = null,
    icon: Int? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { IconTile(icon, tint); Spacer(Modifier.width(14.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke(this)
    }
}
