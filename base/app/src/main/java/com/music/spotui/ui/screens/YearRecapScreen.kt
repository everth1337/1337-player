package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.YearRecap
import com.music.spotui.ui.components.ShareCard
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.popBackStackSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val Dim = Color.White.copy(alpha = 0.72f)

/** One colour per page, dark enough for white text in either theme. */
private val PageColors = listOf(
    Color(0xFF5B2BB5), Color(0xFFA3265E), Color(0xFF14695A), Color(0xFF1F4FA8), Color(0xFF8A4A12), Color(0xFF4A2A8C),
)

/** The way into [YearRecapScreen] from the listening stats, the same in both looks. */
@Composable
internal fun YearRecapCard(navController: NavController, modifier: Modifier = Modifier) {
    val year = remember { YearRecap.current() }
    Column(
        modifier.padding(vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(Brush.horizontalGradient(listOf(PageColors[0], PageColors[1])))
            .clickable { navController.navigate(Routes.YearRecap.route) { launchSingleTop = true } }
            .padding(18.dp),
    ) {
        Text(stringResource(R.string.year_recap_title, year.toString()), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.year_recap_card), color = Dim, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

/**
 * The year in review, a page at a time: minutes, top artists, songs and albums, the months, the
 * habits, and a card to share. Counted on this phone only ([ListenHistory]).
 */
@Composable
fun YearRecapScreen(navController: NavController) {
    val current = remember { YearRecap.current() }
    var picked by rememberSaveable { mutableIntStateOf(0) }
    val loaded by produceState<Pair<List<Int>, YearRecap>?>(null, picked) {
        value = withContext(Dispatchers.IO) {
            val all = ListenHistory.all()
            val years = YearRecap.years(all)
            val year = picked.takeIf { it in years } ?: current.takeIf { it in years } ?: years.firstOrNull() ?: current
            years to YearRecap.of(all, year)
        }
    }
    val (years, recap) = loaded ?: run {
        Box(Modifier.fillMaxSize().background(PageColors[0]))
        return
    }
    val pages = if (recap.listens == 0) 1 else 6
    val pager = rememberPagerState { pages }
    Box(Modifier.fillMaxSize()) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
            Column(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(PageColors[page % PageColors.size], Color(0xFF0B0B12))))
                    .statusBarsPadding().verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, top = 88.dp, bottom = bottomBarsSpace() + 16.dp),
            ) {
                when (page) {
                    0 -> TotalsPage(recap, years) { picked = it }
                    1 -> RankedPage(R.string.recap_top_artists, recap.topArtists, round = true)
                    2 -> RankedPage(R.string.recap_top_tracks, recap.topTracks)
                    3 -> MonthsPage(recap)
                    4 -> HabitsPage(recap)
                    else -> SharePage(recap)
                }
            }
        }
        Column(Modifier.statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(pages) { i ->
                    Box(Modifier.weight(1f).height(3.dp).clip(CircleShape)
                        .background(Color.White.copy(alpha = if (i <= pager.currentPage) 0.95f else 0.3f)))
                }
            }
            IconButton(onClick = { navController.popBackStackSafely() }, modifier = Modifier.padding(start = 8.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.accessibility_navigate_back), tint = Color.White)
            }
        }
    }
}

@Composable
private fun Heading(text: String) =
    Text(text, color = Color.White, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)

@Composable
private fun Big(value: String, label: String) {
    Text(value, color = Color.White, fontSize = 52.sp, lineHeight = 58.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(top = 24.dp))
    Text(label, color = Dim, fontSize = 16.sp)
}

private fun number(n: Number): String = java.text.NumberFormat.getIntegerInstance().format(n)

@Composable
private fun TotalsPage(r: YearRecap, years: List<Int>, onYear: (Int) -> Unit) {
    Heading(stringResource(R.string.year_recap_title, r.year.toString()))
    if (years.size > 1) Row(Modifier.padding(top = 16.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        years.forEach { y ->
            Text(y.toString(), color = if (y == r.year) Color.Black else Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(CircleShape).background(if (y == r.year) Color.White else Color.White.copy(alpha = 0.18f))
                    .clickable { onYear(y) }.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
    if (r.listens == 0) {
        Text(stringResource(R.string.recap_empty), color = Dim, fontSize = 16.sp, modifier = Modifier.padding(top = 24.dp))
        return
    }
    Big(number(r.minutes), stringResource(R.string.year_recap_minutes))
    Text(stringResource(R.string.year_recap_counts, number(r.listens), number(r.tracks), number(r.artists)),
        color = Color.White, fontSize = 17.sp, lineHeight = 26.sp, modifier = Modifier.padding(top = 24.dp))
    r.sinceMs?.let {
        Text(stringResource(R.string.year_recap_since, dateText(it)), color = Dim, fontSize = 13.sp, modifier = Modifier.padding(top = 24.dp))
    }
}

@Composable
private fun dateText(ms: Long): String {
    val locale = Locale.getDefault()
    return remember(ms, locale) { SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMM"), locale).format(Date(ms)) }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun RankedPage(title: Int, list: List<ListenHistory.Ranked>, round: Boolean = false) {
    Heading(stringResource(title))
    val shape = if (round) CircleShape else RoundedCornerShape(10.dp)
    list.forEachIndexed { i, r ->
        val first = i == 0
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = if (first) 24.dp else 14.dp)) {
            Text("${i + 1}", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Black, modifier = Modifier.width(30.dp))
            GlideImage(transition = CrossFade, model = r.cover, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(if (first) 104.dp else 56.dp).clip(shape).background(Color.White.copy(alpha = 0.12f)))
            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                Text(r.name, color = Color.White, fontSize = if (first) 22.sp else 16.sp, lineHeight = if (first) 27.sp else 20.sp,
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(stringResource(R.string.recap_plays, r.count), r.subtitle).filter { it.isNotBlank() }.joinToString(" • "),
                    color = Dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun monthNames(pattern: String): List<String> {
    val locale = Locale.getDefault()
    return remember(pattern, locale) {
        val f = SimpleDateFormat(pattern, locale)
        val cal = Calendar.getInstance().apply { clear(); set(2024, Calendar.JANUARY, 1) }
        List(12) { cal.set(Calendar.MONTH, it); f.format(cal.time).replaceFirstChar { c -> c.titlecase(locale) } }
    }
}

@Composable
private fun MonthsPage(r: YearRecap) {
    Heading(stringResource(R.string.year_recap_months))
    val names = monthNames("LLLL")
    r.bestMonth?.let { Big(names[it], stringResource(R.string.year_recap_best_month, number(r.months[it]))) }
    val max = r.months.max().coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().padding(top = 28.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
        r.months.forEachIndexed { i, m ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height((126f * m / max).coerceAtLeast(3f).dp).clip(RoundedCornerShape(4.dp))
                    .background(Color.White.copy(alpha = if (i == r.bestMonth) 1f else 0.4f)))
                Text(names[i].take(1), color = Dim, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
    r.bestDay?.let {
        Text(stringResource(R.string.year_recap_best_day, dateText(it.startMs), number(it.minutes)), color = Color.White, fontSize = 17.sp,
            lineHeight = 24.sp, modifier = Modifier.padding(top = 24.dp))
    }
}

@Composable
private fun HabitsPage(r: YearRecap) {
    Heading(stringResource(R.string.year_recap_habits))
    r.part?.let {
        val (name, detail) = when (it) {
            YearRecap.DayPart.MORNING -> R.string.year_recap_morning to R.string.year_recap_morning_detail
            YearRecap.DayPart.DAY -> R.string.year_recap_day to R.string.year_recap_day_detail
            YearRecap.DayPart.EVENING -> R.string.year_recap_evening to R.string.year_recap_evening_detail
            YearRecap.DayPart.NIGHT -> R.string.year_recap_night to R.string.year_recap_night_detail
        }
        Text(stringResource(name), color = Color.White, fontSize = 36.sp, lineHeight = 42.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(top = 24.dp))
        Text(stringResource(detail), color = Dim, fontSize = 16.sp, modifier = Modifier.padding(top = 4.dp))
    }
    Big(pluralStringResource(R.plurals.year_recap_days, r.streak, r.streak), stringResource(R.string.year_recap_streak))
    Big(pluralStringResource(R.plurals.year_recap_days, r.activeDays, r.activeDays), stringResource(R.string.year_recap_active))
    r.topAlbums.firstOrNull()?.let {
        Text(stringResource(R.string.year_recap_album, it.name, it.subtitle), color = Color.White, fontSize = 17.sp, lineHeight = 24.sp,
            modifier = Modifier.padding(top = 24.dp))
    }
}

@Composable
private fun SharePage(r: YearRecap) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val title = stringResource(R.string.year_recap_title, r.year.toString())
    val minutes = stringResource(R.string.year_recap_minutes)
    val artists = stringResource(R.string.recap_top_artists)
    val tracks = stringResource(R.string.recap_top_tracks)
    val chooser = stringResource(R.string.year_recap_share)
    Heading(title)
    Big(number(r.minutes), minutes)
    Spacer(Modifier.height(20.dp))
    ShareList(artists, r.topArtists)
    ShareList(tracks, r.topTracks)
    Text(chooser, color = Color.Black, fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 24.dp).fillMaxWidth().clip(CircleShape).background(Color.White.copy(alpha = if (busy) 0.6f else 1f))
            .clickable(enabled = !busy) {
                busy = true
                scope.launch {
                    try {
                        ShareCard.shareYear(context, title, number(r.minutes), minutes,
                            artists to r.topArtists.map { it.name }, tracks to r.topTracks.map { it.name }, r.topTracks.firstOrNull()?.cover.orEmpty(), chooser)
                    } finally { busy = false }
                }
            }.padding(vertical = 14.dp))
    Text(stringResource(R.string.year_recap_private), color = Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 16.dp))
}

@Composable
private fun ShareList(title: String, list: List<ListenHistory.Ranked>) {
    Text(title, color = Dim, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
    list.forEachIndexed { i, r ->
        Text("${i + 1}. ${r.name}", color = Color.White, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
