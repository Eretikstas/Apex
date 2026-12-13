package app.aaps.ui.compose.manageSheet

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.ui.graphics.vector.ImageVector
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.navigation.AimiDashboardDestination
import app.aaps.core.ui.compose.navigation.NavigationRequest
import app.aaps.ui.UiStrings
import app.aaps.ui.compose.dashboard.glass.AIMI_PLUGIN_CLASS_NAME
import app.aaps.ui.compose.dashboard.glass.DashboardV2ToolAction
import app.aaps.ui.compose.dashboard.glass.DashboardV2ToolDestination
import app.aaps.ui.compose.dashboard.glass.aimiContextNavigationRequest

/** Key of the "What AIMI learned" page in the AIMI settings tree (`ApsIntentKey.AimiLearned`). */
private const val AIMI_LEARNED_SCREEN_KEY = "aimi_learned_compose"

/** Key of the AIMI report page in the AIMI settings tree (`ApsIntentKey.AimiReport`). */
private const val AIMI_REPORT_SCREEN_KEY = "aimi_report_compose"

/** Class name of the ML plugin, which holds the AIMI model check and its switches. */
private const val ML_PLUGIN_CLASS_NAME = "MlPlugin"

/** One AIMI tile of the Manage sheet. */
internal data class ManageAimiTile(val label: TextRef, val icon: ImageVector, val request: NavigationRequest)

/**
 * The AIMI and learning screens, so they can be opened from the Manage sheet and not only from deep in the
 * AIMI settings. The protection of each screen is the same as where it opens from today: settings ask for
 * the settings password, the screens that only show values ask for nothing.
 */
internal fun manageAimiTiles(): List<ManageAimiTile> = listOf(
    ManageAimiTile(
        UiStrings.manage_aimi_settings,
        Icons.Default.Tune,
        NavigationRequest.PluginPreferences(pluginKey = AIMI_PLUGIN_CLASS_NAME),
    ),
    ManageAimiTile(
        UiStrings.manage_aimi_learned,
        Icons.Default.School,
        NavigationRequest.PluginPreferences(
            pluginKey = AIMI_PLUGIN_CLASS_NAME,
            composeScreenKey = AIMI_LEARNED_SCREEN_KEY,
            requiredProtection = ProtectionCheck.Protection.NONE,
        ),
    ),
    ManageAimiTile(
        UiStrings.manage_aimi_learners,
        Icons.Default.Psychology,
        NavigationRequest.AimiDashboard(AimiDashboardDestination.ADAPTATION_STATUS),
    ),
    ManageAimiTile(
        UiStrings.manage_aimi_last_decision,
        Icons.Default.Insights,
        NavigationRequest.AimiDashboard(AimiDashboardDestination.ADJUSTMENT_DETAILS),
    ),
    ManageAimiTile(UiStrings.dashboard_v2_tool_advisor, Icons.Default.Settings, DashboardV2ToolAction.ADVISOR.navigationRequest()),
    ManageAimiTile(
        UiStrings.manage_aimi_report,
        Icons.Default.Assessment,
        NavigationRequest.PluginPreferences(
            pluginKey = AIMI_PLUGIN_CLASS_NAME,
            composeScreenKey = AIMI_REPORT_SCREEN_KEY,
            requiredProtection = ProtectionCheck.Protection.NONE,
        ),
    ),
    ManageAimiTile(UiStrings.dashboard_v2_tool_auditor_report, Icons.Default.Assessment, NavigationRequest.AuditorReport),
    ManageAimiTile(UiStrings.dashboard_v2_tool_aimi_context, Icons.Default.Favorite, aimiContextNavigationRequest()),
    ManageAimiTile(UiStrings.dashboard_v2_tool_meal_advisor, Icons.Default.Restaurant, DashboardV2ToolAction.MEAL_ADVISOR.navigationRequest()),
    ManageAimiTile(
        UiStrings.manage_aimi_ml,
        Icons.Default.Psychology,
        NavigationRequest.PluginPreferences(pluginKey = ML_PLUGIN_CLASS_NAME),
    ),
)

private fun DashboardV2ToolAction.navigationRequest(): NavigationRequest =
    (destination as DashboardV2ToolDestination.Navigate).request
