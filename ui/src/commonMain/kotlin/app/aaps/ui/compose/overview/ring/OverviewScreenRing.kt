package app.aaps.ui.compose.overview.ring

import androidx.compose.foundation.layout.Arrangement
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.ui.compose.overview.OverviewChipsColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsRingTheme
import app.aaps.core.ui.compose.LocalRingLook
import app.aaps.core.ui.compose.stringResource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.interfaces.overview.graph.SeriesType
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.model.ActiveSceneState
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TT
import app.aaps.core.interfaces.overview.graph.TbrState
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalConfig
import app.aaps.core.ui.compose.navigation.NavigationRequest
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.ui.compose.LocalClientRole
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.ui.compose.main.TempTargetChipState
import app.aaps.ui.compose.manageSheet.ManageViewModel
import app.aaps.ui.compose.overview.aapsClient.AapsClientStatusCard
import app.aaps.ui.compose.overview.chips.ChipsViewModel
import app.aaps.ui.compose.overview.chips.AutoIsfChip
import app.aaps.ui.compose.overview.graphs.GraphViewModel
import app.aaps.ui.compose.overview.graphs.GraphsSection
import app.aaps.ui.compose.overview.statusLights.StatusViewModel
import app.aaps.ui.compose.scenes.ActiveSceneBanner

/**
 * The "Кольцо" overview for a phone in portrait (our addition, see docs/OUR_CHANGES.md): the ring with glucose and time in
 * range, the period numbers, the plain "why" of the loop's last decision, then the same command chips,
 * AutoISF chip, status lights and graphs as the usual stacked screen. It only reads; it changes nothing in the loop.
 */
@Composable
fun OverviewScreenRing(
    profileName: String,
    isProfileModified: Boolean,
    profileProgress: Float,
    profileSceneManaged: Boolean = false,
    tempTargetText: String,
    tempTargetState: TempTargetChipState,
    tempTargetProgress: Float,
    tempTargetReason: TT.Reason?,
    tempTargetSceneManaged: Boolean = false,
    runningMode: RM.Mode?,
    runningModeText: String,
    runningModeRemaining: String,
    runningModeProgress: Float,
    runningModeSceneManaged: Boolean = false,
    tbrState: TbrState,
    tbrRate: Double = 0.0,
    tbrText: String = "",
    tbrProgress: Float = 0f,
    smbEnabled: Boolean,
    smbBlocked: Boolean = false,
    isSimpleMode: Boolean,
    graphViewModel: GraphViewModel,
    chipsViewModel: ChipsViewModel,
    manageViewModel: ManageViewModel,
    statusViewModel: StatusViewModel,
    statusLightsDef: PreferenceSubScreenDef,
    onNavigate: (NavigationRequest) -> Unit,
    onTbrChipClick: () -> Unit,
    onIobChipClick: () -> Unit,
    paddingValues: PaddingValues,
    activeSceneState: ActiveSceneState? = null,
    sceneExpired: Boolean = false,
    activeSceneChainTargetName: String? = null,
    onEndScene: () -> Unit = {},
    onDismissScene: () -> Unit = {},
    endSceneEnabled: Boolean = true,
    commandsAllowed: Boolean = true,
    formatDuration: (Long) -> String = { ms -> "${(ms / 60000L).toInt()}m" },
    /** The "time to eat" bar, under the scene bar. */
    eatReminderBanner: @Composable () -> Unit = {},
    /** Height of the bars drawn over the content in preview mode (a short window, e.g. split screen); added to the end space. */
    overlaidBarsHeight: Dp = 0.dp,
    modifier: Modifier = Modifier
) {
    val config = LocalConfig.current
    val bgInfoState by graphViewModel.bgInfoState.collectAsStateWithLifecycle()
    val sensitivityUiState by chipsViewModel.sensitivityUiState.collectAsStateWithLifecycle()
    val iobUiState by chipsViewModel.iobUiState.collectAsStateWithLifecycle()
    val cobUiState by chipsViewModel.cobUiState.collectAsStateWithLifecycle()
    val autoIsfFactorsUiState by chipsViewModel.autoIsfFactorsUiState.collectAsStateWithLifecycle()
    val statusState by statusViewModel.uiState.collectAsStateWithLifecycle()
    val ringViewModel: RingViewModel = metroViewModel()
    val ringState by ringViewModel.uiState.collectAsStateWithLifecycle()
    val profileUtil = LocalProfileUtil.current

    val eventualText = ringState.why?.eventualMgdl?.let { profileUtil.fromMgdlToStringWithUnits(it) }

    // Once: the big graph gets its prediction overlay back. It was turned off when the screen had its own "next hours"
    // tile with the loop's prediction; that tile is gone (user 12.12: it only repeated the main graph).
    val preferences = LocalPreferences.current
    LaunchedEffect(Unit) {
        if (preferences.get(BooleanNonKey.OverviewRingPredictionOffDone)) {
            val config = graphViewModel.graphConfigFlow.value
            if (SeriesType.PREDICTIONS !in config.bgOverlays) graphViewModel.updateGraphConfig(config.copy(bgOverlays = config.bgOverlays + SeriesType.PREDICTIONS))
            preferences.put(BooleanNonKey.OverviewRingPredictionOffDone, false)
        }
    }
    val clock by preferences.observe(BooleanKey.OverviewRingClock).collectAsStateWithLifecycle()
    // Once, with the dial (user 13.12): the big graph a bit taller. The user can set its height again (graph pencil).
    LaunchedEffect(clock) {
        if (clock && !preferences.get(BooleanNonKey.OverviewRingClockGraphDone)) {
            val config = graphViewModel.graphConfigFlow.value
            if (config.bgHeight < CLOCK_GRAPH_HEIGHT_DP) graphViewModel.updateGraphConfig(config.copy(bgHeight = CLOCK_GRAPH_HEIGHT_DP))
            preferences.put(BooleanNonKey.OverviewRingClockGraphDone, true)
        }
    }

    // The ring look (user 21.11, cards and tiles like the AIMI screen): light by day, dark navy by night.
    // The 24 hour dial is always dark (user 13.12).
    AapsRingTheme(alwaysDark = clock) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LocalRingLook.current.background)
            .padding(paddingValues)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ActiveSceneBanner(
            activeState = activeSceneState,
            expired = sceneExpired,
            chainTargetName = activeSceneChainTargetName,
            onEndClick = onEndScene,
            onDismiss = onDismissScene,
            endEnabled = endSceneEnabled,
            formatDuration = formatDuration
        )
        eatReminderBanner()
        // The loop's command chips (running mode, profile, temp target, temp basal) at the top, as on the usual screen.
        OverviewChipsColumn(
            runningMode = runningMode,
            runningModeText = runningModeText,
            runningModeRemaining = runningModeRemaining,
            runningModeProgress = runningModeProgress,
            runningModeSceneManaged = runningModeSceneManaged,
            smbEnabled = smbEnabled,
            smbBlocked = smbBlocked,
            profileName = profileName,
            isProfileModified = isProfileModified,
            profileProgress = profileProgress,
            profileSceneManaged = profileSceneManaged,
            tempTargetText = tempTargetText,
            tempTargetState = tempTargetState,
            tempTargetProgress = tempTargetProgress,
            tempTargetReason = tempTargetReason,
            tempTargetSceneManaged = tempTargetSceneManaged,
            tbrState = tbrState,
            tbrRate = tbrRate,
            tbrText = tbrText,
            tbrProgress = tbrProgress,
            iobUiState = iobUiState,
            cobUiState = cobUiState,
            sensitivityUiState = sensitivityUiState,
            crBadge = autoIsfFactorsUiState.cr,
            onNavigate = onNavigate,
            onTbrChipClick = onTbrChipClick,
            onIobChipClick = onIobChipClick,
            commandsAllowed = commandsAllowed,
            showIobCob = false,
            modifier = Modifier.fillMaxWidth()
        )

        val role = LocalClientRole.current
        fun tileAction(shown: Boolean, element: ElementType): (() -> Unit)? =
            if (shown && commandsAllowed && role.allows(element.role)) ({ onNavigate(NavigationRequest.Element(element)) }) else null
        if (clock) {
            // The 24 hour dial with insulin, cannula, battery and sensor in its corners; IOB and COB under it.
            RingClockHero(
                bgInfo = bgInfoState.bgInfo,
                timeAgo = bgInfoState.timeAgoText,
                unitLabel = profileUtil.unitLabel,
                eventualText = eventualText,
                points = ringState.clockPoints,
                prediction = ringState.clockPrediction,
                nowMinute = ringState.clockNowMinute,
                onHour = ringViewModel::selectHour,
                topStart = { StatusTile(statusState.insulinStatus, onClick = tileAction(statusState.showFill, ElementType.FILL)) },
                topEnd = { StatusTile(statusState.sensorStatus, onClick = tileAction(true, ElementType.SENSOR_INSERT)) },
                bottomStart = { StatusTile(statusState.cannulaStatus, onClick = tileAction(statusState.showFill, ElementType.CANNULA_CHANGE)) },
                bottomEnd = { StatusTile(statusState.batteryStatus, onClick = tileAction(statusState.showPumpBatteryChange, ElementType.BATTERY_CHANGE)) },
            )
            RingClockHourCard(summary = ringState.clockHour, onClose = { ringViewModel.selectHour(null) })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RingTile(icon = null, title = stringResource(CoreUiStrings.iob), value = iobUiState.text.ifEmpty { "—" }, modifier = Modifier.weight(1f), onClick = onIobChipClick)
                RingTile(icon = null, title = stringResource(CoreUiStrings.cob), value = cobUiState.text.ifEmpty { "—" }, modifier = Modifier.weight(1f))
            }
        } else {
            // Cannula, insulin left and pump battery on the left of the ring, sensor, IOB and COB on the right.
            RingHero(
                bgInfo = bgInfoState.bgInfo,
                timeAgo = bgInfoState.timeAgoText,
                stats = ringState.stats,
                unitLabel = profileUtil.unitLabel,
                // A tap opens the same action the status row had (fill, cannula change, battery change, sensor insert).
                left = {
                    StatusTile(statusState.insulinStatus, onClick = tileAction(statusState.showFill, ElementType.FILL))
                    StatusTile(statusState.cannulaStatus, onClick = tileAction(statusState.showFill, ElementType.CANNULA_CHANGE))
                    StatusTile(statusState.batteryStatus, onClick = tileAction(statusState.showPumpBatteryChange, ElementType.BATTERY_CHANGE))
                },
                right = {
                    StatusTile(statusState.sensorStatus, onClick = tileAction(true, ElementType.SENSOR_INSERT))
                    RingTile(icon = null, title = stringResource(CoreUiStrings.iob), value = iobUiState.text.ifEmpty { "—" }, onClick = onIobChipClick)
                    RingTile(icon = null, title = stringResource(CoreUiStrings.cob), value = cobUiState.text.ifEmpty { "—" })
                }
            )
        }
        // The dial shows the day itself: no time in range card with it (user 13.12).
        if (!clock) RingPeriodRow(period = ringState.period, stats = ringState.stats, onPick = ringViewModel::selectPeriod)
        RingWhyCard(why = ringState.why, whyTime = ringState.whyTime, eventualText = eventualText, notes = ringState.notes)

        AutoIsfChip(
            state = autoIsfFactorsUiState,
            onNavigate = onNavigate,
            onExpandedChange = chipsViewModel::setAutoIsfChipExpanded,
            onTogglePin = chipsViewModel::toggleAutoIsfPin
        )


        if (config.AAPSCLIENT) {
            val nsClientStatus by graphViewModel.nsClientStatusFlow.collectAsStateWithLifecycle()
            val flavorTint = when {
                config.AAPSCLIENT3 -> AapsTheme.generalColors.flavorClient3Tint
                config.AAPSCLIENT2 -> AapsTheme.generalColors.flavorClient2Tint
                else               -> AapsTheme.generalColors.flavorClient1Tint
            }
            AapsClientStatusCard(
                statusData = nsClientStatus,
                flavorTint = flavorTint
            )
        }

        // The big AAPS graphs can be switched off (Appearance): the tile above keeps the loop's prediction either way,
        // it is calculated by the loop (insulin and carbs on board) whether a graph is shown or not.
        val showGraphs by preferences.observe(BooleanKey.OverviewRingShowGraphs).collectAsStateWithLifecycle()
        if (showGraphs) GraphsSection(
            graphViewModel = graphViewModel, isSimpleMode = isSimpleMode, iobText = iobUiState.text, cobText = cobUiState.text,
            overlaidBarsHeight = overlaidBarsHeight
        )
    }
}
}

/** The big graph height the dial screen starts with (user 13.12: a bit taller than the default 200). */
private const val CLOCK_GRAPH_HEIGHT_DP = 240
