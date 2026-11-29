package li.gkd.app.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable
import li.gkd.db.ActionLog

enum class RouteTransition {
    Standard,
    Editor,
}

/**
 * 所有路由都带同一套过渡。
 *
 * 2026-11-29：原来 Standard 返回空 map（=硬切，所以"应用列表没有动画"），
 * Editor 是另一套竖直滑入。现在统一成 GkNavigationTransitions.standard，
 * 页面切换手感一致，也不再出现"有的有动画、有的没有"。
 */
fun RouteTransition.toMetadata(): Map<String, Any> = GkNavigationTransitions.standard

@Serializable
sealed interface AppRoute : NavKey {
    val transition: RouteTransition
        get() = RouteTransition.Standard
}

@Serializable
data class AppConfigRoute(
    val appId: String,
    val focusLog: ActionLog? = null,
) : AppRoute

@Serializable data object CompanionScopeAppListRoute : AppRoute

@Serializable data object BlockA11yAppListRoute : AppRoute

@Serializable
data object EditBlockAppListRoute : AppRoute {
    override val transition
        get() = RouteTransition.Editor
}

@Serializable data object PrivilegeServiceRoute : AppRoute

@Serializable data class WebViewRoute(val initUrl: String) : AppRoute

@Serializable
data object ActionToastRoute : AppRoute {
    override val transition
        get() = RouteTransition.Editor
}

@Serializable
data object BlockA11ySetupRoute : AppRoute {
    override val transition
        get() = RouteTransition.Editor
}

@Serializable data object HomeRoute : AppRoute

@Serializable data object KeywordRoute : AppRoute


@Serializable data object SupportRoute : AppRoute




@Serializable
data object NotificationTextRoute : AppRoute {
    override val transition
        get() = RouteTransition.Editor
}

@Serializable data object A11yEventLogRoute : AppRoute

@Serializable
data class ActionLogRoute(
    val subsId: Long? = null,
    val appId: String? = null,
) : AppRoute

@Serializable data object ActivityLogRoute : AppRoute

@Serializable data object AboutRoute : AppRoute

@Serializable data object AdvancedPageRoute : AppRoute

@Serializable data object DebugSettingsRoute : AppRoute

@Serializable data object KeepAliveRoute : AppRoute

@Serializable data object MatchDebugRoute : AppRoute

@Serializable data object ExternalCallsRoute : AppRoute

@Serializable data object QuickSettingsTilesRoute : AppRoute

@Serializable data object WorkModeRoute : AppRoute

@Serializable
data class CategoryEditorRoute(val subsId: Long, val categoryKey: Int? = null) : AppRoute {
    override val transition
        get() = RouteTransition.Editor
}

@Serializable
data class RuleExcludeEditorRoute(
    val subsId: Long,
    val groupKey: Int,
    val appId: String? = null,
) : AppRoute {
    override val transition
        get() = RouteTransition.Editor
}

@Serializable
data class SubsAppGroupListRoute(
    val subsItemId: Long,
    val appId: String,
    val focusGroupKey: Int? = null,
) : AppRoute

@Serializable data class SubsAppListRoute(val subsItemId: Long) : AppRoute

@Serializable data class SubsCategoryGroupRoute(val subsId: Long, val categoryKey: Int?) : AppRoute

@Serializable data class SubsCategoryRoute(val subsItemId: Long) : AppRoute

@Serializable
data class SubsGlobalGroupExcludeRoute(val subsItemId: Long, val groupKey: Int) : AppRoute

@Serializable
data class SubsGlobalGroupListRoute(val subsItemId: Long, val focusGroupKey: Int? = null) : AppRoute

@Serializable
data class UpsertRuleGroupRoute(
    val subsId: Long,
    val groupKey: Int? = null,
    val appId: String? = null,
    val forward: Boolean = false,
) : AppRoute {
    override val transition
        get() = RouteTransition.Editor
}

