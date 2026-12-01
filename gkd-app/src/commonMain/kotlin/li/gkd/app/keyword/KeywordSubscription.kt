/*
 * 灵犀跳跃 —— 基于 gkd-kit/gkd 修改 (GPL-3.0-only)
 *
 * 灵犀喂养的内置订阅。
 *
 * 思路：不再让灵犀在外层"抢跑"（那套双通道同步一直出问题），
 * 而是把它变成订阅里的一组普通全局规则，交给同一个引擎、同一条通道执行。
 * 这样只有一套调度、一套点击，物理上不可能出现跨通道双点，也不会再和订阅"抢同一颗按钮"。
 *
 * 关键性能点：**选择器必须带字面量**，例如 [text*="跳过"]。
 * 带字面量的文本选择器会生成 FastQuery（FastQuery.Text），
 * 查询走系统无障碍文本索引（findAccessibilityNodeInfosByText）而不是整树遍历，
 * 所以速度和灵犀引擎原来的做法是同一量级 —— 这是这套方案成立的前提。
 *
 * 本订阅不进数据库、不可编辑、不可删除：每次都由代码重新生成，跟着版本走。
 * 开关只有一个：设置 → 灵犀喂养（全局）。单应用开关沿用 keywordAppMode。
 */
package li.gkd.app.keyword

import li.gkd.app.subscription.RawSubscription

object KeywordSubscription {
    /** 内置订阅 id，负数不会和线上订阅冲突 */
    const val ID = -1000L

    const val NAME = "灵犀喂养"

    private const val GROUP_KEY = -1

    /**
     * 词表：只保留简体「跳过」一个词。
     *
     * `[text*="跳过"]` 是**包含**匹配，所以下面这些写法都能命中：
     *   「跳过」「跳过 5」「跳过5s」「5s|跳过」「跳过(3)」「跳过｜3秒」
     * 反过来「跳过 5s」这种"数字在后面"的同样命中（前缀一致）。
     * 繁体/「关闭广告」用不到 —— 它们会让每轮多跑几个选择器，收益却很小。
     */
    private val WORDS = listOf("跳过")

    /**
     * 生成内置订阅。
     *
     * 只在"需要它生效"的时候才调用：激活码不对或全局关闭时，调用方干脆不注入这个订阅。
     * 组本身恒为 enable=true —— 避免"订阅存在但组被判定为关闭"这种中间状态。
     *
     * @param disabledApps 单应用关闭列表（keywordAppMode 里值为 "off" 的包名）
     */
    fun build(disabledApps: Set<String>): RawSubscription {
        // 一条规则一个组，而不是一个组塞 8 条规则。
        //
        // 原因：同一组内的规则共用一份执行状态（actionCount / actionTriggerTime），
        // 组级的 actionMaximum 更是整组共享 —— 8 条规则共用"最多 1 次"时，
        // 第一条点过之后其余 7 条立刻被判成"已达上限"，在 status 判定处就被跳过了，
        // 表现为"规则在清单里、却一条都不执行"。
        // 拆成独立组之后，每条规则有自己的计数，互不影响。
        val apps =
            if (disabledApps.isEmpty()) null
            else
                disabledApps.map {
                    RawSubscription.RawGlobalApp(
                        id = it,
                        enable = false,
                        activityIds = null,
                        excludeActivityIds = null,
                        versionCode = null,
                        versionName = null,
                    )
                }
        // 关键：整组只有 1 条规则，用 anyMatches 表达"任一词、任一属性命中"。
        // 每条规则每轮都要刷新一次根节点（一次跨进程调用），拆成 8 条的话
        // 每轮就是 8 次白开销 —— 关键词再快也要排队等前面 7 条。
        val selectors =
            WORDS.flatMap { word ->
                listOf(
                    // 叶子节点优先：腾讯视频那种「互动广告 跳过」并排的容器，
                    // 文字里也含"跳过"，但点它的中心会落在两个词中间 → 进广告。
                    // 先命中"自己就是文字节点"的那个，落点才准。
                    "[childCount=0][text*=\"$word\"]",
                    // 文字包含：跳过 / 跳过 5 / 跳过5s / 5s|跳过 / 跳过(3)
                    "[text*=\"$word\"]",
                    // 无障碍描述里的跳过
                    "[desc*=\"$word\"]",
                )
            }.distinct()
        val groups = listOf(buildGroup(0, "开屏广告", selectors, apps))
        return RawSubscription(
            id = ID,
            name = NAME,
            version = 1,
            author = "灵犀跳跃",
            globalGroups = groups,
        )
    }

    private fun buildGroup(
        key: Int,
        name: String,
        selectors: List<String>,
        apps: List<RawSubscription.RawGlobalApp>?,
    ) = RawSubscription.RawGlobalGroup(
        key = key,
        name = name,
        desc = name,
        enable = true,
        scopeKeys = null,
        actionCd = null,
        actionDelay = 0L,
        fastQuery = true,
        matchRoot = false,
        matchDelay = 0L,
        // 必须是 null，不能写 0：判定是 `matchTime != null && time - changed > matchTime + matchDelay`
        // → 写 0 等于"匹配时间窗 0ms"，页面一变就立刻 MatchTimeout，规则一条都跑不了。
        matchTime = null,

        // 单条规则：页面内最多点一次，换页面重置
        actionMaximum = 1,
        resetMatch = "activity",
        actionCdKey = null,
        actionMaximumKey = null,
        priorityTime = null,
        priorityActionMaximum = null,
        // 越小越先跑：灵犀排在最前，抢在订阅规则之前出手
        order = -1000,
        forcedTime = null,
        snapshotUrls = null,
        excludeSnapshotUrls = null,
        exampleUrls = null,
        matchAnyApp = null,
        matchSystemApp = false,
        matchLauncher = false,
        disableIfAppGroupMatch = null,
        rules = listOf(globalRule(key, name, selectors)),
        apps = apps,
    )

    private fun globalRule(key: Int, name: String, matches: List<String>) =
        RawSubscription.RawGlobalRule(
            key = key,
            name = name,
            actionCd = null,
            actionDelay = null,
            fastQuery = null,
            matchRoot = null,
            matchDelay = null,
            matchTime = null,
            // 每条规则各自"页面内最多点一次"
            actionMaximum = 1,
            resetMatch = "activity",
            actionCdKey = null,
            actionMaximumKey = null,
            priorityTime = null,
            priorityActionMaximum = null,
            order = null,
            forcedTime = null,
            snapshotUrls = null,
            excludeSnapshotUrls = null,
            exampleUrls = null,
            preKeys = null,
            action = "clickCenter",
            position = null,
            swipeArg = null,
            matches = null,
            excludeMatches = null,
            excludeAllMatches = null,
            // anyMatches = OR 语义：命中第一个就跳出，不会把 8 个选择器全跑一遍
            anyMatches = matches,
            apps = null,
        )
}
