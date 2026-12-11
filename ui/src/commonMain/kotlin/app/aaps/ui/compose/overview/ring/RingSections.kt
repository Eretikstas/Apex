package app.aaps.ui.compose.overview.ring

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.aaps.core.interfaces.aps.LoopNote
import app.aaps.core.interfaces.overview.graph.BgInfoData
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import kotlin.math.roundToInt

private val RING_SIZE = 140.dp
private val RING_STROKE = 11.dp

@Composable
private fun BgRange.color(): Color = when (this) {
    BgRange.HIGH     -> AapsTheme.generalColors.bgHigh
    BgRange.IN_RANGE -> AapsTheme.generalColors.bgInRange
    BgRange.LOW      -> AapsTheme.generalColors.bgLow
}

/**
 * The ring card (night look, user 21.11): the ring in the middle - its arc is the time in range of the chosen period
 * (low part, in range, high part), glucose with arrow, unit, delta and age inside - with status tiles on both sides.
 */
@Composable
internal fun RingHero(
    bgInfo: BgInfoData?,
    timeAgo: String,
    stats: RingStats?,
    unitLabel: String,
    left: @Composable ColumnScope.() -> Unit,
    right: @Composable ColumnScope.() -> Unit
) {
    val low = AapsTheme.generalColors.bgLow
    val inRange = AapsTheme.generalColors.bgInRange
    val high = AapsTheme.generalColors.bgHigh
    val track = MaterialTheme.colorScheme.surfaceVariant
    GlassCard {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), content = left)
            Box(modifier = Modifier.size(RING_SIZE), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.size(RING_SIZE)) {
                    val stroke = RING_STROKE.toPx()
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    val topLeft = Offset(stroke / 2, stroke / 2)
                    drawArc(track, -90f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
                    if (stats != null) {
                        var start = -90f
                        for ((pct, c) in listOf(stats.lowPct to low, stats.inRangePct to inRange, stats.highPct to high)) {
                            val sweep = (pct * 3.6).toFloat()
                            if (sweep > 0.5f) drawArc(c, start, sweep - 0.5f, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Butt))
                            start += sweep
                        }
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = bgInfo?.bgText ?: "—",
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Bold,
                            color = bgInfo?.bgRange?.color() ?: MaterialTheme.colorScheme.onSurface,
                            textDecoration = if (bgInfo?.isOutdated == true) TextDecoration.LineThrough else null
                        )
                        bgInfo?.trendArrow?.symbol?.let { Text(it, style = MaterialTheme.typography.titleLarge, color = bgInfo.bgRange.color()) }
                    }
                    Text(unitLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    bgInfo?.deltaText?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
                    Text(timeAgo, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), content = right)
        }
    }
}

/** The period chips and the numbers of the chosen period. */
@Composable
internal fun RingPeriodRow(period: RingPeriod, stats: RingStats?, onPick: (RingPeriod) -> Unit) {
    GlassCard {
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
            RingPeriod.entries.forEach { p ->
                FilterChip(
                    selected = p == period,
                    onClick = { onPick(p) },
                    label = {
                        Text(
                            stringResource(
                                when (p) {
                                    RingPeriod.H3   -> UiStrings.ring_period_3h
                                    RingPeriod.DAY  -> UiStrings.ring_period_day
                                    RingPeriod.WEEK -> UiStrings.ring_period_week
                                }
                            )
                        )
                    }
                )
            }
        }
        if (stats == null) Text(stringResource(UiStrings.ring_no_stats), style = MaterialTheme.typography.bodyMedium)
        else {
            Text(stringResource(UiStrings.ring_in_range, stats.inRangePct.roundToInt()), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(UiStrings.ring_low_high, stats.lowPct.roundToInt(), stats.highPct.roundToInt(), stats.cvPct.roundToInt()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    }
}

/** "Почему": the plain words of the loop's last decision, what it did, a limit if one cut it, and the expected end. */
@Composable
internal fun RingWhyCard(why: RingWhy?, whyTime: Long, eventualText: String?, notes: List<LoopNote> = emptyList()) {
    if (why == null && notes.isEmpty()) return
    GlassCard {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(stringResource(UiStrings.ring_why_title), style = MaterialTheme.typography.labelLarge)
            if (why != null) RingWhyBody(why, whyTime, eventualText)
            notes.forEach { note ->
                Text(note.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun RingWhyBody(why: RingWhy, whyTime: Long, eventualText: String?) {
    val dateUtil = LocalDateUtil.current
    Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
        Text(
            when (why.family) {
                RingWhyFamily.NO_DATA    -> stringResource(UiStrings.ring_why_no_data)
                RingWhyFamily.LOW        -> stringResource(UiStrings.ring_why_low)
                RingWhyFamily.ENOUGH_IOB -> stringResource(UiStrings.ring_why_enough_iob)
                RingWhyFamily.MEAL       -> stringResource(UiStrings.ring_why_meal, why.cobG.roundToInt())
                RingWhyFamily.RISE       -> stringResource(UiStrings.ring_why_rise)
                RingWhyFamily.IN_RANGE   -> stringResource(UiStrings.ring_why_in_range)
                RingWhyFamily.UNKNOWN    -> stringResource(UiStrings.ring_why_unknown)
            },
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            when (val a = why.action) {
                is RingAction.Smb       ->
                    if (a.rateUph != null && a.durationMin != null) stringResource(UiStrings.ring_act_smb_tbr, a.units, a.rateUph, a.durationMin)
                    else stringResource(UiStrings.ring_act_smb, a.units)

                is RingAction.ZeroBasal -> stringResource(UiStrings.ring_act_zero, a.durationMin)
                is RingAction.TempBasal -> stringResource(UiStrings.ring_act_tbr, a.rateUph, a.durationMin)
                RingAction.NoChange     -> stringResource(UiStrings.ring_act_none)
            },
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold
        )
        if (why.limitWantedU != null && why.limitGivenU != null)
            Text(stringResource(UiStrings.ring_limited, why.limitWantedU, why.limitGivenU), style = MaterialTheme.typography.bodyMedium)
        eventualText?.let { Text(stringResource(UiStrings.ring_eventual, it), style = MaterialTheme.typography.bodyMedium) }
        if (whyTime > 0) Text(
            stringResource(UiStrings.ring_decided_at, dateUtil.timeString(whyTime)),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
