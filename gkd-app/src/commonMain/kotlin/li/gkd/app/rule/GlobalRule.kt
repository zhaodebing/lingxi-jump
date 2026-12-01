package li.gkd.app.rule

import li.gkd.app.model.AppInfo
import li.gkd.app.subscription.RawSubscription

class GlobalRule(
    rawRule: RawSubscription.RawGlobalRule,
    g: ResolvedGlobalGroup,
    appInfoCache: Map<String, AppInfo>,
    runtime: RuleRuntime,
) :
    ResolvedRule(
        rule = rawRule,
        g = g,
        runtime = runtime,
    ) {
    val groupExcludeAppIds = g.groupExcludeAppIds
    val group = g.group
    private val matchAnyApp = g.matchAnyApp
    private val groupAppIds = group.apps.orEmpty().mapTo(mutableSetOf()) { it.id }
    private val apps =
        (groupAppIds + rawRule.apps.orEmpty().map { it.id })
            // Only installed apps can supply runtime activity events (issue #619).
            .filter { appInfoCache.isEmpty() || it in appInfoCache }
            .associateWith { id ->
                RuleScopePolicy.globalScope(
                    checkNotNull(RuleScopePolicy.globalApp(group, rawRule, id)),
                    appInfoCache[id],
                    id in groupAppIds,
                )
            }

    override val type = "global"

    override fun sameScope(other: ResolvedRule): Boolean =
        other is GlobalRule &&
            apps == other.apps &&
            groupExcludeAppIds == other.groupExcludeAppIds &&
            matchAnyApp == other.matchAnyApp &&
            group.matchAnyApp == other.group.matchAnyApp &&
            group.matchSystemApp == other.group.matchSystemApp &&
            group.matchLauncher == other.group.matchLauncher

    override fun matchActivity(appId: String, activityId: String?): Boolean {
        // 灵犀喂养（内置订阅）：只用"全局开关 + 单应用开关"决定，不参与订阅层的各种
        // 适用性判定（桌面/系统应用/matchAnyApp/应用组同名排除…）。
        // 理由：这组规则是按词表自动生成的，本来就该对所有普通应用生效；
        // 走通用判定时会被判成"不适用"，导致规则进了清单却一条都不执行。
        if (g.subsItem.id == li.gkd.app.keyword.KeywordSubscription.ID) {
            return appId !in groupExcludeAppIds
        }
        val environment = runtime.environment()
        return RuleScopePolicy.matchGlobalActivity(
            apps[appId],
            RuleScopePolicy.globalDefaultOffReason(
                group,
                appId,
                environment.launcherAppId,
                environment.systemAppIds,
                matchAnyApp,
                explicitlyIncluded = apps[appId]?.explicitlyIncluded == true,
            ) == null,
            appId,
            activityId,
            appId in groupExcludeAppIds,
            excludeData,
        )
    }
}
