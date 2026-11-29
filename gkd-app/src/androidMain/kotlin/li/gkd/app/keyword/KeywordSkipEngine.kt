/*
 * 灵犀跳跃 —— 基于 gkd-kit/gkd 修改 (GPL-3.0-only)
 *
 * 灵犀喂养引擎：按文字找开屏广告的「跳过」并点掉。
 *
 * 三个设计点：
 *   1. 找节点用系统文本索引（findAccessibilityNodeInfosByText），由无障碍框架
 *      在目标应用进程内完成，一次跨进程调用就返回候选；只有索引没命中时才回退
 *      一次有限深度的遍历。整树遍历的代价与页面规模成正比，索引查找不是。
 *   2. 整页否决：页面里出现列表/网页容器就一个都不点，避免在信息流里误触
 *      「跳过」之类的普通文字。
 *   3. 时间闸：只在应用进入前台后的一小段时间内动作，并对内容变化事件分档节流，
 *      广告页每秒几十条事件也不会把电池吃穿。
 *
 * 激活码只是本地开关，校验在 KeywordActivation 里（存的是码点混淆后的值）。
 */
package li.gkd.app.keyword

import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import li.gkd.app.matching.SkipDispatcher
import li.gkd.app.matching.input.currentTopActivity
import li.gkd.app.record.KeywordRecord
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.settings.SettingsStore

object KeywordSkipEngine {
    /**
     * 内置词表（精简版）。
     *
     * 每个词都是一次系统索引查询，所以越少越快。这 4 个覆盖了
     * 绝大多数开屏广告的跳过按钮；「跳过 5」「跳过(3)」这类会被
     * 「跳过」的包含匹配一起命中，不需要单独列。
     */
    private val BASE_WORDS = listOf("跳过", "跳過", "略過", "关闭广告")

    /** 视为"装饰"的字符：归一化后清理首尾用 */
    private val DECORATIONS = charArrayOf('(', ')', '（', '）', ':', '：', '|', '｜', '·', '>', '»', '/', '\\', '-')

    /** 倒计时残留："5s 跳过" → "s跳过"、"5秒后跳过" → "秒后跳过"，比对前削掉 */
    private val COUNTDOWN_TRIM = charArrayOf('s', '秒', '后')

    /** 出现这些词说明是广告主体或付费按钮，不是跳过按钮 */

    private val NEGATIVE_WORDS = listOf("vip", "会员", "元", "块")

    /**
     * 页面级否决的判据：无障碍树里只要出现这些容器（且有实际尺寸），整页放弃。
     *
     * 开屏广告是"一张图 + 一个跳过"，页面里不会有列表容器；而信息流页面
     * （RecyclerView / ListView / WebView）一定会有 —— 这类页面里的「跳过」
     * 往往是内容的一部分，点了就是误触。
     */
    private val CONTENT_CONTAINERS =
        listOf("EditText", "RecyclerView", "ViewPager", "WebView", "ScrollView", "ListView")

    /** 这些是别的功能，不是开屏跳过 */
    private val EXCLUDE_WORDS =
        listOf("联网", "网络", "片头", "片尾", "引导", "登录", "注册", "介绍", "验证", "教程", "课程", "视频")

    /** 完全不处理的包 */
    private val BLOCKED =
        listOf(
            "com.tencent.mm",
            "com.eg.android.AlipayGphone",
            "com.tencent.tmgp.pubgmhd",
            "com.tencent.tmgp.sgame",
            "com.lingxi.jump",
        )

    /** 页面否决扫描的节点预算 */
    private const val VETO_MAX_NODES = 300

    /** 回退 BFS 时的节点预算（只在索引没命中时才用） */
    private const val FALLBACK_MAX_NODES = 120

    /** 同一界面两次动作的最小间隔 */
    private const val ACTION_GAP_MS = 1200L

    /** 同一个按钮在这个时间内不重复点（换应用会清零，见 handle） */
    private const val SAME_TARGET_GAP_MS = 2500L

    /** 定时补探的时间点（毫秒）。开屏广告的「跳过」通常在 300~800ms 才渲染出来 */
    private val PROBE_DELAYS = longArrayOf(80L, 260L, 520L, 900L, 1400L)

    /** 内容变化事件的查找节流（开屏窗口期之外）。广告页这类事件每秒几十条 */
    private const val SEARCH_GAP_MS = 400L

    /** 开屏窗口期内的节流。首跳就发生在这两秒里，这里放快一点 */
    private const val FAST_SEARCH_GAP_MS = 120L

    /** 开屏窗口期：应用进入前台后的这段时间才用 FAST_SEARCH_GAP_MS */
    private const val SPLASH_WINDOW_MS = 2_500L

    /**
     * 允许"整树兜底遍历"的窗口。
     *
     * 文本索引（findAccessibilityNodeInfosByText）一次跨进程调用就能拿到候选，
     * 而兜底遍历要读上百个节点的 text/desc/visible/childCount —— 每个都是一次跨进程调用。
     * 开屏广告只出现在应用进入前台后的几秒内，所以窗口期之外只走索引：
     * 日常使用（刷信息流、看页面）不再为"这一页有没有跳过按钮"反复扫树。
     */
    private const val FALLBACK_WINDOW_MS = 6_000L

    /** 窗口根节点缓存的有效期 */
    private const val ROOTS_CACHE_MS = 250L

    /** 手指按在屏幕上多久之内不动手（刚点完最近任务就打开时会撞上） */
    private const val FINGER_HOLD_MS = 750L

    @Volatile private var fingerDown = false
    private var fingerAt = 0L

    private var lastActionAt = 0L

    /**
     * 刚刚点过的那个按钮（文字 + 位置）。
     *
     * 腾讯视频的互动广告点不动，于是每个内容变化事件都会再找到同一个「跳过」、
     * 再点一次 —— 90 秒里点了 40 多次，日志刷屏、耗电，页面也可能被点乱。
     * 同一个按钮 2.5 秒内只点一次。
     */
    private var lastTargetKey: String? = null
    private var lastTargetAt = 0L

    /** 上一次见到的前台包名，用来判断"是不是新的一次前台会话" */
    private var lastForegroundApp: String? = null

    /** 进入应用的时间点：开屏窗口期（节流分档）从这一刻算起 */
    private var appEnterAt = 0L

    private val handler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var lastSearchAt = 0L

    /** 窗口根节点缓存：同一瞬间的事件回调与补探共用一次 Binder 往返 */
    private var rootsCache: List<AccessibilityNodeInfo> = emptyList()
    private var rootsCacheAt = 0L

    /** 桌面包名。缓存后不再每条事件都做一次 PackageManager IPC */
    @Volatile private var launcherPackage: String? = null

    /** 状态栏高度（像素）。-1 表示还没取过 */
    @Volatile private var statusBarPx = -1

    fun noteTouchStart() {
        fingerDown = true
        fingerAt = SystemClock.elapsedRealtime()
    }

    fun noteTouchEnd() {
        fingerDown = false
    }


    private fun settings() = SettingsRepository.settings.value

    /** 是否已激活。校验只有一处：KeywordActivation.activated() */
    private fun isActivated(): Boolean = activated(settings())

    private fun activated(store: SettingsStore): Boolean =
        store.keywordEnabled && KeywordActivation.activated(store.keywordText)

    fun onA11yEvent(service: Any?, event: AccessibilityEvent) {
        // 无障碍事件在系统线程回调，任何未捕获异常都会让服务停止工作。
        runCatching { handle(service, event) }
    }

    private fun handle(service: Any?, event: AccessibilityEvent) {
        val svc = service as? android.accessibilityservice.AccessibilityService ?: return
        val type = event.eventType
        val isStateChange = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (!isStateChange && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return

        // 一次事件只读一次设置快照
        val store = settings()
        if (!activated(store)) return
        if (fingerHeld()) return

        val top = currentTopActivity
        val appId = top.appId
        if (appId.isEmpty()) return

        // 换了前台应用（含回到桌面）= 新的一次前台会话。
        // 用户清后台再打开同一应用时，广告还在同一位置、还是同样的文字，
        // 不清这个记忆，第二次就会被当成"刚点过的按钮"而不点。
        val newSession = appId != lastForegroundApp
        if (newSession) {
            lastForegroundApp = appId
            lastTargetKey = null
            lastTargetAt = 0L
            lastActionAt = 0L
            // 换了应用，上一页的根节点缓存必须作废
            rootsCache = emptyList()
            rootsCacheAt = 0L
        }
        // 桌面不可能有开屏广告 —— 之前会误点桌面上的「跳过」类文字。
        // resolveActivity 是 PackageManager IPC，广告页每秒几十条事件时不能每条都查一次。
        if (isLauncherApp(svc, appId)) return
        if (isBlockedApp(appId)) return
        // 按应用通道：该应用被指定"只走订阅"时，灵犀喂养不参与
        if (store.keywordAppMode[appId] == "off") return

        // 换应用 = 新的一次前台会话，顺带安排几次补探（80ms 起，见 PROBE_DELAYS）
        if (newSession) {
            scheduleProbes(svc, appId)
        }

        val now = SystemClock.elapsedRealtime()

        // 事件分级：内容变化事件在开屏窗口期内 120ms 一次（首跳就发生在这两秒里），
        // 之后回到 300ms —— 信息流页面每秒几十条内容事件，长期 120ms 太费电。
        val inSplashWindow = appEnterAt > 0 && now - appEnterAt <= SPLASH_WINDOW_MS
        val gap = if (inSplashWindow) FAST_SEARCH_GAP_MS else SEARCH_GAP_MS
        if (!isStateChange && now - lastSearchAt < gap) return

        attempt(svc, appId, top.activityId)
    }

    /**
     * 找目标并点击。事件和定时补探共用同一条路径。
     */
    private fun attempt(
        svc: android.accessibilityservice.AccessibilityService,
        appId: String,
        activityId: String?,
    ) {
        val now = SystemClock.elapsedRealtime()
        // 同一应用两次动作至少间隔 ACTION_GAP_MS；换应用时这个时间点会被清零
        if (now - lastActionAt < ACTION_GAP_MS) return

        lastSearchAt = now
        val allowDeepSearch = appEnterAt > 0 && now - appEnterAt <= FALLBACK_WINDOW_MS
        val found = locateTarget(svc, allowDeepSearch) ?: return

        val targetKey = targetKeyOf(found)
        if (targetKey != null && targetKey == lastTargetKey && now - lastTargetAt < SAME_TARGET_GAP_MS) {
            return
        }

        val markRect =
            runCatching {
                    val r = android.graphics.Rect()
                    found.getBoundsInScreen(r)
                    r
                }
                .getOrNull()

        val mode = settings().keywordClickMode[appId]
        var usedMode: String? = null
        // 唯一执行点击的入口。它只做跨通道去重：灵犀自己的节流
        // （同目标 2.5s、同界面 1.2s）已经够了，别在门里再叠一层。
        val outcome =
            SkipDispatcher.dispatchNow(
                SkipDispatcher.Target(
                    appId = appId,
                    activityId = activityId,
                    source = SkipDispatcher.SOURCE_KEYWORD,
                    x = markRect?.centerX() ?: -1,
                    y = markRect?.centerY() ?: -1,
                ),
            ) {
                // 点一次，并如实返回用的是哪种方式（不能再点第二次来"试探"）
                usedMode = clickAndReport(svc, found, mode)
                usedMode != null
            }
        if (outcome != SkipDispatcher.Result.Dispatched) return
        val appliedMode = usedMode
        if (appliedMode != null && appliedMode != mode) {
            runCatching {
                SettingsRepository.updateSettings {
                    it.copy(keywordClickMode = it.keywordClickMode + (appId to appliedMode))
                }
            }
        }

        lastActionAt = SystemClock.elapsedRealtime()
        lastTargetKey = targetKey
        lastTargetAt = lastActionAt
        KeywordRecord.write(appId, activityId)
    }

    /**
     * 在所有应用窗口里找一个可点的「跳过」。
     *
     * 先找候选（文本索引，毫秒级）再做整页否决扫描（最多 300 个节点）：
     * 冷启动前几百毫秒页面往往是空的，这个顺序能让空探测不必付扫描的钱。
     */
    private fun locateTarget(
        svc: android.accessibilityservice.AccessibilityService,
        allowDeepSearch: Boolean,
    ): AccessibilityNodeInfo? {
        for (root in applicationRoots(svc)) {
            val candidate = findTarget(root, allowDeepSearch) ?: continue
            if (pageVetoed(root)) continue
            return candidate
        }
        return null
    }

    /** 进入应用后的定时补探：事件驱动有时太晚，这里按 PROBE_DELAYS 补几枪 */
    private fun scheduleProbes(
        svc: android.accessibilityservice.AccessibilityService,
        appId: String,
    ) {
        appEnterAt = SystemClock.elapsedRealtime()
        for (delay in PROBE_DELAYS) {
            handler.postDelayed(
                {
                    runCatching {
                        if (lastForegroundApp != appId) return@postDelayed
                        if (currentTopActivity.appId != appId) return@postDelayed
                        if (!isActivated()) return@postDelayed
                        if (fingerHeld()) return@postDelayed
                        attempt(svc, appId, currentTopActivity.activityId)
                    }
                },
                delay,
            )
        }
    }

    /** 按钮身份：文字 + 屏幕位置。用来判断"是不是刚刚点过的那个" */
    private fun targetKeyOf(node: AccessibilityNodeInfo): String? =
        runCatching {
                val rect = android.graphics.Rect()
                node.getBoundsInScreen(rect)
                val label = node.text?.toString() ?: node.contentDescription?.toString() ?: ""
                "$label@${rect.left},${rect.top},${rect.right},${rect.bottom}"
            }
            .getOrNull()

    /** 节点面积，用来在多个候选里挑最小的那个（跳过按钮通常很小） */
    private fun nodeArea(node: AccessibilityNodeInfo): Long =
        runCatching {
                val rect = android.graphics.Rect()
                node.getBoundsInScreen(rect)
                if (rect.isEmpty) Long.MAX_VALUE else rect.width().toLong() * rect.height()
            }
            .getOrDefault(Long.MAX_VALUE)

    /** 可见性：不可见的节点点了也没用 */
    private fun isVisible(node: AccessibilityNodeInfo): Boolean =
        runCatching { node.isVisibleToUser }.getOrDefault(false)

    /** 取当前所有应用窗口的根节点（腾讯视频的广告常在独立窗口里，只查第一个会漏） */
    private fun applicationRoots(
        service: android.accessibilityservice.AccessibilityService,
    ): List<AccessibilityNodeInfo> {
        // 一次事件爆发里补探和事件回调常常前后脚各取一次，窗口列表 150ms 内不会变
        val now = SystemClock.elapsedRealtime()
        if (rootsCache.isNotEmpty() && now - rootsCacheAt < ROOTS_CACHE_MS) return rootsCache
        val roots =
            runCatching {
                    service.windows
                        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                        .mapNotNull { runCatching { it.root }.getOrNull() }
                        .ifEmpty {
                            listOfNotNull(
                                runCatching { service.rootInActiveWindow }.getOrNull(),
                            )
                        }
                }
                .getOrElse { emptyList() }
        rootsCache = roots
        rootsCacheAt = now
        return roots
    }

    /**
     * 系统文本索引查找：无障碍框架在目标进程内按文本包含匹配，毫秒级。
     * 命中多个节点时取面积最小的那个 —— 跳过按钮通常很小，
     * 而大容器（信息流卡片、整屏广告）点中心会落到主体上。
     */
    private fun findByIndex(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (word in BASE_WORDS) {
            val nodes =
                runCatching { root.findAccessibilityNodeInfosByText(word) }.getOrNull()
                    ?: continue
            val candidates =
                nodes.filter { node ->
                    val label =
                        labelOf(
                            runCatching { node.text?.toString() }.getOrNull(),
                            runCatching { node.contentDescription?.toString() }.getOrNull(),
                        )
                    label != null &&
                        acceptable(label) &&
                        isVisible(node) &&
                        isLeaf(node)
                }
            if (candidates.isNotEmpty()) return candidates.minByOrNull { nodeArea(it) }
        }
        return null
    }

    /**
     * 先走系统文本索引（一次跨进程调用），只有在 [allowDeepSearch] 时才做整树兜底遍历。
     * 兜底只对"索引找不到、但页面上确实有跳过按钮"的边角情况有用，代价却与页面规模成正比。
     */
    private fun findTarget(
        root: AccessibilityNodeInfo,
        allowDeepSearch: Boolean,
    ): AccessibilityNodeInfo? =
        findByIndex(root) ?: if (allowDeepSearch) findByBfs(root) else null

    /** 兜底：索引没命中时遍历一次（只读 text / desc，不读别的属性） */
    private fun findByBfs(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < FALLBACK_MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            val text = runCatching { node.text?.toString() }.getOrNull()
            val desc = runCatching { node.contentDescription?.toString() }.getOrNull()
            val label = labelOf(text, desc)
            // 叶子节点 + 文字合格（整页否决在 locateTarget 里做）
            if (label != null &&
                acceptable(label) &&
                isVisible(node) &&
                isLeaf(node)
            ) {
                return node
            }
            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until minOf(count, 10)) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun labelOf(text: String?, desc: String?): String? {
        val t = text?.trim()
        if (!t.isNullOrEmpty()) return t
        val d = desc?.trim()
        if (!d.isNullOrEmpty()) return d
        return null
    }

    /**
     * 只处理叶子节点（childCount == 0）。
     *
     * 带子节点的容器即使有文字也不是按钮，点它的中心往往落在别的东西上 ——
     * 信息流里那种不可点的「跳过」小字就是典型。
     */
    private fun isLeaf(node: AccessibilityNodeInfo): Boolean =
        runCatching { node.childCount == 0 }.getOrDefault(false)

    /**
     * 整页否决。
     *
     * 遍历整棵树，只要出现 CONTENT_CONTAINERS 里的容器且有实际尺寸，就认定
     * "这不是开屏广告页"，这一页一个都不点。否决是按整页判断的，不按候选节点的
     * 位置判断 —— 否则「跳过」两个字只要不在容器节点里面就能绕过去。
     */
    private fun pageVetoed(root: AccessibilityNodeInfo): Boolean {
        val screen = screenArea()
        var hasContainer = false
        // "广告盖在内容之上"：整屏大图，而且它自己不在列表容器里面。
        // 百度网盘的广告层和文件列表是并排的两棵子树 —— 这种情况不该否决；
        // 酷安信息流里的大图是列表项的一部分 —— 那种不算，照旧否决。
        var adOutsideContainer = false

        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Boolean>>()
        stack.addLast(root to false)
        var visited = 0
        while (stack.isNotEmpty() && visited < VETO_MAX_NODES) {
            val (node, insideContainer) = stack.removeLast()
            visited++
            val className = runCatching { node.className?.toString() }.getOrNull().orEmpty()
            // 面积要跨进程读 boundingBox，只有"可能是容器/大图"的节点才算，其余只读类名
            val maybeContainer =
                className.isNotEmpty() && CONTENT_CONTAINERS.any { className.contains(it) }
            val isContainer = maybeContainer && nodeArea(node) > 0L
            if (isContainer) hasContainer = true
            if (!isContainer && !insideContainer && screen > 0L && isMediaClass(className)) {
                if (nodeArea(node) >= screen * 55 / 100) adOutsideContainer = true
            }
            if (hasContainer && adOutsideContainer) return false

            val nextInside = insideContainer || isContainer
            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until minOf(count, 12)) {
                runCatching { node.getChild(i) }.getOrNull()?.let { stack.addLast(it to nextInside) }
            }
        }
        return hasContainer
    }

    /** 整屏广告的载体：图片 / 视频 / Surface */
    private fun isMediaClass(className: String): Boolean =
        className.contains("ImageView") ||
            className.contains("VideoView") ||
            className.contains("SurfaceView")

    private fun screenArea(): Long =
        runCatching {
                val dm = android.content.res.Resources.getSystem().displayMetrics
                dm.widthPixels.toLong() * dm.heightPixels
            }
            .getOrDefault(0L)

    /**
     * 文字是否可接受：
     *   · 长度 ≤ 14
     *   · 不含排除词（跳过联网 / 片头 / 引导…）
     *   · 必须以下列词开头，且剩下的部分为空或只有"装饰 + 数字"
     */
    /**
     * 文字是否是我们想点的那个按钮。
     *
     * 先把空格、数字、全角符号归一化再比对，一份词表就覆盖所有倒计时写法：
     *   "跳过 5"    → "跳过"
     *   "跳过(3)"   → "跳过"
     *   "5s 跳过"   → "跳过"（去掉 s）
     *   "5秒后跳过" → "跳过"（去掉 秒/后）
     *
     * 归一化后仍要求整体等于某个词，所以 "跳过广告领奖励" 这类不会被误判。
     */
    private fun acceptable(value: String): Boolean {
        val raw = value.trim()
        // 跳过按钮的文案都很短，超过 10 个字的一律不是
        if (raw.isEmpty() || raw.length > 10) return false
        if (EXCLUDE_WORDS.any { raw.contains(it) }) return false
        // 负面词：广告主体或付费按钮，不是跳过
        if (NEGATIVE_WORDS.any { raw.contains(it) }) return false

        val normalized = normalize(raw)
        if (normalized.isEmpty()) return false
        // 「跳过｜」「跳过()」这类：先削掉首尾装饰符
        val stripped = normalized.trim { it in DECORATIONS }
        // 「5s 跳过」→「s跳过」、「5秒后跳过」→「秒后跳过」：再削掉倒计时残留
        val loose = stripped.trim(*COUNTDOWN_TRIM)
        return BASE_WORDS.any { word ->
            normalized == word || stripped == word || loose == word
        }
    }

    /** 去掉空格、数字、全角变半角；英文转小写 */
    private fun normalize(value: String): String {
        val sb = StringBuilder(value.length)
        for (c in value) {
            when {
                c.isWhitespace() -> {}
                c.isDigit() -> {}
                c == '：' -> sb.append(':')
                c == '（' -> sb.append('(')
                c == '）' -> sb.append(')')
                c == '｜' -> sb.append('|')
                else -> sb.append(c.lowercaseChar())
            }
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------- 点击

    /**
     * 点击策略：
     *   · 普通位置 → 真实触摸优先（广告 SDK 只认触摸）
     *   · 按钮在状态栏范围内 → 无障碍点击优先（手势容易被状态栏吃掉）
     * 两者都不成功就返回 false，交给上层决定。
     */
    /**
     * 按应用记住的方式去点，返回实际生效的通道（`touch` / `action`）。
     *
     * 记住的那一种是优先尝试，失败才换另一种 —— 只点一次，不做重复试探。
     * 没有记忆时：按钮在状态栏范围内用无障碍点击（手势会被状态栏吃掉），否则真实触摸优先。
     */
    private fun clickAndReport(
        service: android.accessibilityservice.AccessibilityService,
        node: AccessibilityNodeInfo,
        preferred: String?,
    ): String? {
        // 节点矩形只取一次：判断"是否在状态栏里"和真正落点用的是同一份数据
        val rect =
            runCatching {
                    val r = android.graphics.Rect()
                    node.getBoundsInScreen(r)
                    r
                }
                .getOrNull()
        fun touch() = clickAt(service, rect).takeIf { it }?.let { "touch" }
        fun action() = clickNode(node).takeIf { it }?.let { "action" }
        return when (preferred) {
            "touch" -> touch() ?: action()
            "action" -> action() ?: touch()
            else -> {
                val statusBar = statusBarHeight(service)
                val underStatusBar = rect != null && statusBar > 0 && rect.centerY() < statusBar
                if (underStatusBar) action() ?: touch() else touch() ?: action()
            }
        }
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean =
        runCatching { node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            .getOrDefault(false)

    /**
     * 在节点自己的中心点发一次真实触摸。
     *
     * 绝不下移去"避开状态栏"：百度网盘在真按钮下面叠了一张一模一样的「跳过」大图，
     * 往下偏正好点在那张假图上，等于没点。状态栏挡住的情况改用无障碍点击（见调用方）。
     */
    private fun clickAt(
        service: android.accessibilityservice.AccessibilityService,
        rect: android.graphics.Rect?,
    ): Boolean {
        if (rect == null || rect.isEmpty) return false
        val x = rect.centerX()
        val y = rect.centerY()
        return runCatching {
                val path =
                    android.graphics.Path().apply {
                        moveTo(x.toFloat(), y.toFloat())
                    }
                val stroke =
                    android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 40)
                val gesture =
                    android.accessibilityservice.GestureDescription.Builder()
                        .addStroke(stroke)
                        .build()
                service.dispatchGesture(gesture, null, null)
            }
            .getOrDefault(false)
    }

    /** 状态栏高度（像素）。取不到就返回 0，不做任何偏移。只查一次，之后用缓存。 */
    private fun statusBarHeight(service: android.accessibilityservice.AccessibilityService): Int {
        val cached = statusBarPx
        if (cached >= 0) return cached
        val value =
            runCatching {
                    val res = service.resources
                    val id = res.getIdentifier("status_bar_height", "dimen", "android")
                    if (id > 0) res.getDimensionPixelSize(id) else 0
                }
                .getOrDefault(0)
        statusBarPx = value
        return value
    }

    /** 完全不处理的包。BLOCKED 里的条目连同其子包一起挡掉 */
    private fun isBlockedApp(appId: String): Boolean =
        BLOCKED.any { appId == it || (appId.startsWith(it) && appId.getOrNull(it.length) == '.') }

    /** 当前前台是不是桌面。包名缓存一次，别每条事件都做一次 PackageManager IPC */
    private fun isLauncherApp(
        service: android.accessibilityservice.AccessibilityService,
        appId: String,
    ): Boolean {
        val home =
            launcherPackage
                ?: runCatching {
                        val intent =
                            android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                                addCategory(android.content.Intent.CATEGORY_HOME)
                            }
                        service.packageManager
                            .resolveActivity(
                                intent,
                                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
                            )
                            ?.activityInfo
                            ?.packageName
                            .orEmpty()
                    }
                    .getOrDefault("")
                    .also { launcherPackage = it }
        return home.isNotEmpty() && home == appId
    }

    private fun fingerHeld(): Boolean {
        if (!fingerDown) return false
        if (SystemClock.elapsedRealtime() - fingerAt > FINGER_HOLD_MS) {
            fingerDown = false
            return false
        }
        return true
    }
}
