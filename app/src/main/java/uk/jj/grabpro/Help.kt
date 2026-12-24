package uk.jj.grabpro

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import androidx.compose.foundation.verticalScroll

/** First-use help: the walkthrough shown once (and again from Settings › Help), and one-off tips. */
object Tips {
    /** Set to show the walkthrough again. */
    val walkthrough = MutableStateFlow(false)
    /** Tips dismissed in this run, so they vanish at once. */
    val seen = MutableStateFlow(emptySet<String>())

    fun isSeen(id: String) = id in seen.value || id in Prefs.tipsSeen

    fun dismiss(id: String) {
        Prefs.tipsSeen = Prefs.tipsSeen + id
        seen.value = seen.value + id
    }

    fun reset() {
        Prefs.tipsSeen = emptySet()
        seen.value = emptySet()
    }

    const val HOME = "home_grab"
    const val SHEET = "sheet_quality"
    const val DOWNLOADS = "downloads_subs"
    const val FILES = "files_menu"
}

private class HelpPage(val icon: Int, val title: String, val body: String, val accent: Boolean = false)

private val PAGES = listOf(
    HelpPage(R.drawable.ic_download, "Download anything",
        "Videos, music, pictures and files from almost any site. Open the page in Grab Pro's browser, tap the red Download button and pick a quality."),
    HelpPage(R.drawable.ic_share, "Send it from any app",
        "Tap Share on a video in another app and choose Grab Pro. Copied a link? Grab Pro offers to download it. The Quick Settings tile and home-screen widget grab a copied link in one tap."),
    HelpPage(R.drawable.ic_layers, "Everything on the page",
        "Press and hold the Download button to see every video, picture and file on a page, and grab several at once."),
    HelpPage(R.drawable.ic_subs, "Follow and forget",
        "Subscribe to a channel or playlist and its new videos download by themselves, on Wi-Fi while your phone charges."),
    HelpPage(R.drawable.ic_lock, "Yours, and private",
        "Trim, convert, compress and join in Files. Lock Grab Pro and keep anything in the encrypted vault. No accounts, no adverts, no tracking.", accent = true),
)

/** The swipe-through walkthrough. Skip leaves at once. */
@Composable
fun HelpWalkthrough(startPage: Int = 0, onDone: () -> Unit) {
    val pager = rememberPagerState(initialPage = startPage) { PAGES.size }
    val scope = rememberCoroutineScope()
    val pro = LocalPro.current
    val last = pager.currentPage == PAGES.lastIndex
    BackHandler { if (pager.currentPage > 0) scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } else onDone() }

    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2A0C14), Color(0xFF0A0A0D), Color(0xFF0A0A0D)))),
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Grab", style = MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(6.dp))
                    ProBadge(small = true)
                }
                Spacer(Modifier.weight(1f))
                AnimatedVisibility(!last, enter = fadeIn(), exit = fadeOut()) {
                    TextButton(onClick = onDone) { Text("Skip", color = Color.White.copy(alpha = 0.75f)) }
                }
            }
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { i ->
                val page = PAGES[i]
                val offset = ((pager.currentPage - i) + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                BoxWithConstraints(Modifier.fillMaxSize()) {
                val room = maxHeight
                Column(
                    // Scrolls when the screen is too short for the picture and the words together.
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room).padding(horizontal = 32.dp).graphicsLayer {
                        alpha = lerp(1f, 0.3f, offset)
                        val sc = lerp(1f, 0.9f, offset); scaleX = sc; scaleY = sc
                    },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        val glow = if (page.accent) pro.gold else Brand.Red
                        Box(Modifier.size(260.dp).background(Brush.radialGradient(listOf(glow.copy(alpha = 0.42f), glow.copy(alpha = 0.12f), Color.Transparent))))
                        Box(Modifier.size(170.dp).clip(CircleShape).border(1.5.dp, pro.gold.copy(alpha = 0.5f), CircleShape))
                        Box(
                            Modifier.size(118.dp).clip(RoundedCornerShape(36.dp))
                                .background(Brush.linearGradient(if (page.accent) listOf(pro.gold, Color(0xFFB8862F)) else listOf(Brand.Red, Brand.RedDeep))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(page.icon), null, tint = Color.White, modifier = Modifier.size(58.dp))
                        }
                    }
                    Spacer(Modifier.height(44.dp))
                    Text(page.title, style = MaterialTheme.typography.headlineMedium, color = Color.White, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        page.body, style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.78f), textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 440.dp),
                    )
                }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalArrangement = Arrangement.Center) {
                PAGES.indices.forEach { i ->
                    val on = i == pager.currentPage
                    val w by animateDpAsState(if (on) 26.dp else 8.dp, tween(250), label = "dot")
                    Box(Modifier.padding(horizontal = 4.dp).height(8.dp).width(w).clip(RoundedCornerShape(50))
                        .background(if (on) Brand.Red else Color.White.copy(alpha = 0.25f)))
                }
            }
            PrimaryButton(
                if (last) "Start using Grab Pro" else "Next", Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 20.dp),
                icon = if (last) R.drawable.ic_check else R.drawable.ic_forward,
            ) {
                if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
            }
        }
    }
}

/** A one-off tip with "Got it". Once dismissed it never shows again (Settings › Help brings them back). */
@Composable
fun TipCard(id: String, title: String, text: String, modifier: Modifier = Modifier, icon: Int = R.drawable.ic_sparkle) {
    val seen by Tips.seen.collectAsState()
    var show by remember(id) { mutableStateOf(!Tips.isSeen(id)) }
    if (id in seen) show = false
    val pro = LocalPro.current
    AnimatedVisibility(show, enter = fadeIn(), exit = fadeOut() + shrinkVertically()) {
        Surface(
            modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
        ) {
            Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 6.dp)) {
                Box(
                    Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(Brush.linearGradient(listOf(Brand.Red, pro.gold))),
                    contentAlignment = Alignment.Center,
                ) { Icon(painterResource(icon), null, tint = Color.White, modifier = Modifier.size(18.dp)) }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                    TextButton(onClick = { Tips.dismiss(id) }, modifier = Modifier.align(Alignment.End)) { Text("Got it") }
                }
            }
        }
    }
}
