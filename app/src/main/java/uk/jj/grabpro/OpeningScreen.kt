package uk.jj.grabpro

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

/**
 * The 2-second animated opening. On a dark stage the gold ring of the vault draws itself, Grab's download
 * arrow drops into it, the tray closes underneath with a flash and a burst of gold sparks, then the
 * "Grab PRO" word mark rises in with a light sweeping across the gold badge, and the whole stage
 * dissolves into the app underneath.
 */
@Composable
fun OpeningScreen(onFinished: () -> Unit) {
    // One clock runs the whole 2 seconds; each part works out its own progress from it (see [OpeningFrame]).
    val clock = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        clock.animateTo(OPENING_MS, tween(OPENING_MS.toInt(), easing = LinearEasing))
        onFinished()
    }
    OpeningFrame(clock.value)
}

const val OPENING_MS = 2000f

/** The opening as it looks [ms] milliseconds in. */
@Composable
fun OpeningFrame(ms: Float) {
    val ease = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val dropEase = CubicBezierEasing(0.5f, 0f, 0.3f, 1.35f)      // falls, then settles with a small bounce
    fun part(start: Float, dur: Float, e: androidx.compose.animation.core.Easing = ease) =
        e.transform(((ms - start) / dur).coerceIn(0f, 1f))
    val ring = part(0f, 620f, FastOutSlowInEasing)
    val glow = part(0f, 900f)
    val drop = part(160f, 520f, dropEase)
    val tray = part(560f, 260f)
    val burst = part(640f, 700f, LinearEasing)
    val title = part(820f, 480f)
    val shine = part(1080f, 520f, FastOutSlowInEasing)
    val line = part(1000f, 420f)
    val out = part(1660f, 340f, LinearEasing)

    val gold = Brand.Gold
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = 1f - out }
            .background(Brush.verticalGradient(listOf(Color(0xFF1C0910), Color(0xFF0B0A0E), Color(0xFF060609))))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .semantics { contentDescription = "Grab Pro" },
        contentAlignment = Alignment.Center,
    ) {
        // Slowly turning light rays behind the mark, fading out towards the edges.
        Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            val c = Offset(size.width / 2f, size.height / 2f - 60.dp.toPx())
            val r = 420.dp.toPx()
            val bands = List(36) { if (it % 2 == 0) Color(0xFFFF3B55).copy(alpha = 0.10f * glow) else Color.Transparent }
            rotate(-30f + 24f * (ms / OPENING_MS), c) { drawCircle(Brush.sweepGradient(bands + bands.first(), c), r, c) }
            drawCircle(Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0.5f), Color.Transparent), c, r), r, c, blendMode = BlendMode.DstIn)
        }
        // Gold dust drifting upwards, twinkling.
        Canvas(Modifier.fillMaxSize()) {
            for (i in 0 until 46) {
                val fx = ((i * 0.6180339f) % 1f)
                val fy = ((i * 0.3819660f + 0.17f) % 1f)
                val rise = (ms / OPENING_MS) * (40f + (i % 7) * 12f)
                val x = fx * size.width
                val y = ((fy * size.height - rise.dp.toPx()) % size.height + size.height) % size.height
                val tw = 0.5f + 0.5f * sin(ms / 140f + i * 1.7f)
                val a = glow * (0.10f + 0.32f * tw) * (1f - out)
                drawCircle(if (i % 4 == 0) Color.White else gold, radius = (0.7f + (i % 3) * 0.55f).dp.toPx(), center = Offset(x, y), alpha = a)
            }
        }

        // Stage light: a red glow behind the mark, with a faint gold rim.
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f - 40.dp.toPx())
            val r = 260.dp.toPx() * (0.55f + 0.45f * glow)
            drawCircle(Brush.radialGradient(listOf(Color(0xFFFF3B55).copy(alpha = 0.34f * glow), Color.Transparent), c, r), r, c)
            drawCircle(Brush.radialGradient(listOf(gold.copy(alpha = 0.10f * glow), Color.Transparent), c, r * 0.6f), r * 0.6f, c)
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.offset(y = (-20).dp).graphicsLayer {
            val s = 1f + 0.06f * out
            scaleX = s; scaleY = s
        }) {
            Canvas(Modifier.size(236.dp)) {
                val u = size.minDimension / 108f            // drawn on the same 108-unit grid as the app icon
                val c = Offset(size.width / 2f, size.height / 2f)
                fun p(x: Float, y: Float) = Offset(c.x + (x - 54f) * u, c.y + (y - 54f) * u)

                // Sparks thrown out when the arrow lands.
                if (burst in 0.001f..0.999f) {
                    val b = burst
                    for (i in 0 until 22) {
                        val a = (i * 137.5f + 20f) * (Math.PI / 180f).toFloat()
                        val speed = 26f + (i * 7 % 13)
                        val d = (30f + speed * b) * u
                        val pt = Offset(c.x + cos(a) * d, c.y + 2f * u + sin(a) * d)
                        drawCircle(if (i % 3 == 0) Color.White else gold, radius = (1.9f - 1.4f * b) * u, center = pt, alpha = (1f - b) * 0.95f)
                    }
                    // Shock ring
                    drawCircle(gold.copy(alpha = 0.55f * (1f - b)), radius = (30f + 26f * b) * u, center = p(54f, 51f), style = Stroke(width = 1.4f * u * (1f - b) + 0.3f))
                }

                // The vault: a deep red disc inside the ring, lit from above, with a fine inner rim.
                val vc = p(54f, 50f)
                drawCircle(
                    Brush.radialGradient(listOf(Color(0xFF6A1424), Color(0xFF2A0A12), Color(0xFF12060A)), Offset(vc.x, vc.y - 10f * u), 34f * u),
                    radius = 25.6f * u, center = vc, alpha = ring,
                )
                drawCircle(gold.copy(alpha = 0.28f * ring), radius = 23.4f * u, center = vc, style = Stroke(width = 0.5f * u))
                // A soft glow round the ring.
                rotate(-90f, vc) {
                    for ((w, a) in listOf(9f to 0.07f, 5.5f to 0.14f)) drawArc(
                        color = gold.copy(alpha = a * (0.6f + 0.4f * glow)), startAngle = 0f, sweepAngle = 360f * ring, useCenter = false,
                        topLeft = p(27f, 23f), size = Size(54f * u, 54f * u), style = Stroke(width = w * u, cap = StrokeCap.Round),
                    )
                }
                // A spark that rides the tip of the ring as it draws.
                if (ring in 0.02f..0.995f) {
                    val ang = (-90f + 360f * ring) * (Math.PI / 180f).toFloat()
                    val tip = Offset(vc.x + cos(ang) * 27f * u, vc.y + sin(ang) * 27f * u)
                    drawCircle(Brush.radialGradient(listOf(Color.White, gold.copy(alpha = 0.6f), Color.Transparent), tip, 7f * u), 7f * u, tip)
                }

                // The gold ring (vault door), drawn round as it appears.
                rotate(-90f, p(54f, 50f)) {
                    drawArc(
                        brush = Brush.sweepGradient(Brand.goldSweep, p(54f, 50f)),
                        startAngle = 0f, sweepAngle = 360f * ring, useCenter = false,
                        topLeft = p(27f, 23f), size = Size(54f * u, 54f * u),
                        style = Stroke(width = 2.8f * u, cap = StrokeCap.Round),
                    )
                }
                // Flash on the ring when the arrow lands.
                if (tray > 0f) drawCircle(
                    Color.White.copy(alpha = 0.35f * (1f - burst)), radius = 27f * u, center = p(54f, 50f), style = Stroke(width = 1.2f * u),
                )

                // The arrow drops from above into the ring.
                val fall = (1f - drop) * -46f
                val arrowAlpha = (drop * 3f).coerceIn(0f, 1f)
                val arrow = Path().apply {
                    moveTo(p(54f, 33f + fall).x, p(54f, 33f + fall).y); lineTo(p(54f, 55f + fall).x, p(54f, 55f + fall).y)
                    moveTo(p(45f, 46.5f + fall).x, p(45f, 46.5f + fall).y); lineTo(p(54f, 55.5f + fall).x, p(54f, 55.5f + fall).y)
                    lineTo(p(63f, 46.5f + fall).x, p(63f, 46.5f + fall).y)
                }
                if (drop < 0.98f) drawLine(
                    Brush.verticalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.55f * (1f - drop) * arrowAlpha)), p(54f, 33f + fall - 22f).y, p(54f, 33f + fall).y),
                    p(54f, 33f + fall - 22f), p(54f, 33f + fall), strokeWidth = 3.2f * u, cap = StrokeCap.Round,
                )
                drawPath(arrow, Color.White.copy(alpha = arrowAlpha), style = Stroke(width = 6.2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))

                // The tray closes underneath: its sides rise from the middle outwards.
                if (tray > 0f) {
                    val t = tray
                    val half = 13f * t
                    val trayPath = Path().apply {
                        moveTo(p(54f - half, 58.5f + 3.5f * (1f - t)).x, p(54f - half, 58.5f + 3.5f * (1f - t)).y)
                        lineTo(p(54f - half, 62f).x, p(54f - half, 62f).y)
                        quadraticTo(p(54f - half, 65f).x, p(54f - half, 65f).y, p(54f - half + 3f * t, 65f).x, p(54f - half + 3f * t, 65f).y)
                        lineTo(p(54f + half - 3f * t, 65f).x, p(54f + half - 3f * t, 65f).y)
                        quadraticTo(p(54f + half, 65f).x, p(54f + half, 65f).y, p(54f + half, 62f).x, p(54f + half, 62f).y)
                        lineTo(p(54f + half, 58.5f + 3.5f * (1f - t)).x, p(54f + half, 58.5f + 3.5f * (1f - t)).y)
                    }
                    drawPath(trayPath, Color.White, style = Stroke(width = 6.2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }

            Spacer(Modifier.height(18.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.graphicsLayer {
                    alpha = title
                    translationY = (1f - title) * 22.dp.toPx()
                },
            ) {
                Text(
                    "Grab", fontFamily = Manrope, fontWeight = FontWeight.ExtraBold,
                    fontSize = 44.sp, letterSpacing = (-0.8f + 3f * (1f - title)).sp,
                    style = TextStyle(brush = Brush.verticalGradient(listOf(Color.White, Color(0xFFE9DDD3)))),
                )
                Spacer(Modifier.width(10.dp))
                // The gold badge, with a band of light passing across it.
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Brand.goldGradient)
                        .drawWithContent {
                            drawContent()
                            val x = -size.width + 2.2f * size.width * shine
                            drawRect(
                                Brush.linearGradient(
                                    listOf(Color.Transparent, Color.White.copy(alpha = 0.75f), Color.Transparent),
                                    start = Offset(x, 0f), end = Offset(x + size.width * 0.6f, size.height),
                                ),
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "PRO", color = Color(0xFF2A1600), fontFamily = Manrope, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp,
                        letterSpacing = 2.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Download anything. Keep it yours.",
                color = Color.White.copy(alpha = 0.62f), fontFamily = Manrope, fontWeight = FontWeight.Medium, fontSize = 15.sp,
                modifier = Modifier.graphicsLayer {
                    alpha = line
                    translationY = (1f - line) * 12.dp.toPx()
                },
            )
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier
                    .size(width = (64f * line).dp, height = 3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Brush.horizontalGradient(listOf(Brand.Red, Brand.Gold))),
            )
        }
    }
}
