package li.gkd.app.settings

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import li.gkd.app.app.AppGroupFlags
import li.gkd.app.app.AppSort
import li.gkd.app.rule.RuleDisplayMode
import li.gkd.app.rule.RuleSort

@Serializable
data class SettingsStore(
    val enableAutomator: Boolean = false,
    val automatorMode: Int = AutomatorMode.A11y.value,
    val enableMatch: Boolean = true,
    val enableStatusService: Boolean = false,
    val enableStatusOverlay: Boolean = true,
    val excludeFromRecents: Boolean = false,
    /** 灵犀喂养：总开关 */
    val keywordEnabled: Boolean = false,
    /** 灵犀喂养：用户填的词，空格分隔 */
    val keywordText: String = "",
    /**
     * 按应用的通道选择。键是包名，值：
     *   "keyword"      该应用只走灵犀喂养（订阅规则不参与）
     *   "subscription" 该应用只走订阅规则（灵犀喂养不参与）
     * 不在表里 = 两条通道都正常
     */
    val keywordAppMode: Map<String, String> = emptyMap(),

    /**
     * 每个应用"哪种点击方式有效"：值 `touch` 或 `action`。
     * 广告 SDK 差异很大，有的只认真实触摸，有的只认无障碍点击；
     * 记下成功的那一种，下次直接用它，省掉一半无效点击。
     */
    val keywordClickMode: Map<String, String> = emptyMap(),
    val httpServerPort: Int = 8888,
    val updateSubsInterval: Long = SubscriptionUpdateInterval.Daily,
    val captureVolumeChange: Boolean = false,
    val toastWhenClick: Boolean = true,
    val actionToast: String = "灵犀跳跃",
    val autoClearMemorySubs: Boolean = false,
    val useSystemToast: Boolean = false,
    val useCustomNotifText: Boolean = false,
    val useCustomNotifSubtitle: Boolean = false,
    val customNotifTitle: String = "灵犀跳跃",
    val customNotifText: String = "",
    val updateChannel: Int = UpdateChannel.Stable.value,
    val appSort: Int = AppSort.ByUsedTime.value,
    val showBlockApp: Boolean = true,
    val appRuleSort: Int = RuleSort.ByDefault.value,
    val appRuleSummaryDisplayMode: Int = RuleDisplayMode.Flat.value,
    val subsAppRuleDisplayMode: Int = RuleDisplayMode.Flat.value,
    val subsAppSort: Int = AppSort.ByUsedTime.value,
    val subsCategorySort: Int = AppSort.ByUsedTime.value,
    val subsAppShowUninstall: Boolean = false,
    val subsAppGroupType: Int = AppGroupFlags.Installed,
    val subsCategoryGroupType: Int = AppGroupFlags.Installed,
    val subsAppShowBlock: Boolean = false,
    val subsCategoryShowBlock: Boolean = false,
    val subsExcludeSort: Int = AppSort.ByUsedTime.value,
    val subsExcludeShowBlockApp: Boolean = true,
    val subsExcludeShowInnerDisabledApp: Boolean = true,
    val subsPowerWarn: Boolean = true,
    val enableBlockA11yAppList: Boolean = false,
    val blockA11yAppListFollowMatch: Boolean = true,
    @SerialName("a11yAppSort") val serviceScopeAppSort: Int = AppSort.ByUsedTime.value,
    val appGroupType: Int = AppGroupFlags.Installed,
    @SerialName("a11yAppGroupType") val serviceScopeAppGroupType: Int = appGroupType,
    val subsExcludeAppGroupType: Int = appGroupType,
    val showDisabledRule: Boolean = true,
) {
    val useA11y
        get() = automatorMode == AutomatorMode.A11y.value

    val useAutomation
        get() = automatorMode == AutomatorMode.Automation.value
}
