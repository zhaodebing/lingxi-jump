/*
 * 灵犀跳跃 —— 基于 gkd-kit/gkd 修改 (GPL-3.0-only)
 *
 * 灵犀喂养的"防乱跳"闸门。规则管线本身不管这些，所以在动作执行前判一次。
 *
 * 四道闸，每一道都是踩过坑之后才定下来的：
 *
 *   1. 时间窗：只在应用进入前台后的一小段时间内动手（后台/刷信息流时不动）
 *   2. 列表内否决：目标落在 RecyclerView/ListView/GridView/ScrollView 里 → 不点
 *      （酷安信息流里的「跳过」小字就在这里）
 *   3. 输入框否决：页面上有 EditText（搜索页/表单页）→ 不点
 *      （知乎搜索页那种引导浮层里的「跳过」就是这么误触的）
 *      例外：页面被一整张大图盖住且它不在列表里（百度网盘/百度地图那种广告层）
 *   4. 次数上限：同一 应用+界面 最多 4 次；重新进入应用时清零
 *
 * 注意：**不再要求目标节点"可点击"**。微博开屏的「跳过」文字节点本身不可点，
 * 点击事件挂在更上面的容器上；早期版本因此把微博挡掉了，而坐标点击本来就不需要这个属性。
 */
package li.gkd.app.matching.action

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import li.gkd.app.matching.input.appChangeTime

object KeywordGuard {
    /** 应用进入前台后的动作窗口 */
    private const val WINDOW_MS = 8_000L

    /** 同一页面最多点几次（点不走就别再点） */
    private const val MAX_PER_PAGE = 4

    /** 往上找容器最多看几层 */
    private const val ANCESTOR_DEPTH = 6

    /** 扫描整页找输入框的节点上限 */
    private const val SCAN_LIMIT = 120

    private val SCROLLERS =
        listOf("RecyclerView", "ListView", "GridView", "ScrollView", "ViewPager")

    /**
     * 搜索类控件特征（类名或控件 id）。知乎启动页右上角的搜索图标就是这一类：
     * 它的父容器可点，只看"可点性"会把搜索当成跳过按钮，点了直接进搜索页。
     */
    private val SEARCH_MARKERS =
        listOf("SearchView", "search_", "searchbox", "et_search", "btn_search", "iv_search")

    private const val SEARCH_DEPTH = 3

    /** 整页扫描结果的缓存时长 */
    private const val FORM_CACHE_MS = 1_200L

    /** 整页扫描太贵（每次上百个节点跨进程读），同一页面 1.2 秒内只算一次 */
    private var formCacheKey: String? = null
    private var formCacheAt = 0L
    private var formCacheValue = false

    private var pageKey: String? = null
    private var pageCount = 0
    private var enterAt = 0L
    private var changeAt = 0L

    /**
     * 是否放行这一次点击。
     *
     * @param appId 当前前台应用
     * @param activityId 当前界面（可为空）
     * @param node 规则匹配到的目标节点
     */
    /** 当前这一页是不是已经点过了（点过就不用再补探了） */
    fun isPageHandled(appId: String): Boolean = pageCount > 0 && pageKey?.startsWith("$appId/") == true

    fun allow(
        service: AccessibilityService?,
        appId: String,
        activityId: String?,
        node: AccessibilityNodeInfo,
    ): Boolean {
        val now = SystemClock.elapsedRealtime()
        val change = appChangeTime
        if (change != changeAt) {
            changeAt = change
            enterAt = now
            pageKey = null
            pageCount = 0
        }
        if (enterAt == 0L) enterAt = now
        if (now - enterAt > WINDOW_MS) return veto("window")
        // 列表内否决只针对"信息流里的文字小字"：目标自己就在滚动容器里、
        // 且它所在的那一层没有盖住大半屏。百度网盘/地图那种"广告层压在列表上"的情况
        // 目标同样在容器链里，但它是整屏广告的一部分 —— 必须放行，否则永远点不动。
        if (insideScroller(node) && !looksLikeOverlay(node, service)) {
            return veto("in_list")
        }
        if (isSearchLike(node)) return veto("search_like")

        val key = "$appId/${activityId.orEmpty()}"
        if (key != pageKey) {
            pageKey = key
            pageCount = 0
        }
        if (pageCount >= MAX_PER_PAGE) return veto("page_limit")
        if (blockedByForm(service, node)) return veto("form_page")
        pageCount++
        return true
    }

    private fun veto(reason: String): Boolean {
        return false
    }

    /** 祖先链里是否有搜索框/搜索按钮的特征（知乎启动页右上角的搜索图标就是这种） */
    private fun isSearchLike(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth <= SEARCH_DEPTH) {
            val self: AccessibilityNodeInfo = current
            val className = runCatching { self.className?.toString() }.getOrNull().orEmpty()
            val viewId = runCatching { self.viewIdResourceName }.getOrNull().orEmpty()
            val hit =
                SEARCH_MARKERS.any { marker ->
                    className.contains(marker, true) || viewId.contains(marker, true)
                }
            if (hit) return true
            current = runCatching { self.parent }.getOrNull()
            depth++
        }
        return false
    }

    /**
     * 目标是不是"盖在页面上的广告层"的一部分。
     *
     * 判断依据：从目标往上找，只要有某一层的面积达到屏幕的 45% 以上，
     * 说明这是一个覆盖整屏的层（开屏广告），不是在信息流里滚动的小字。
     */
    private fun looksLikeOverlay(node: AccessibilityNodeInfo, service: AccessibilityService?): Boolean {
        val screen = screenArea(service)
        if (screen <= 0) return false
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        val rect = Rect()
        while (current != null && depth <= ANCESTOR_DEPTH) {
            val self: AccessibilityNodeInfo = current
            if (runCatching { self.getBoundsInScreen(rect) }.isSuccess && !rect.isEmpty) {
                val area = rect.width().toLong() * rect.height()
                if (area * 100 >= screen * 45) return true
            }
            current = runCatching { self.parent }.getOrNull()
            depth++
        }
        return false
    }

    /** 目标是否落在滚动容器里 */
    private fun insideScroller(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth <= ANCESTOR_DEPTH) {
            val self: AccessibilityNodeInfo = current
            val className = runCatching { self.className?.toString() }.getOrNull().orEmpty()
            if (SCROLLERS.any { className.contains(it) }) return true
            current = runCatching { self.parent }.getOrNull()
            depth++
        }
        return false
    }

    /**
     * 页面上有输入框（搜索/表单/引导浮层）时，一律不点。
     *
     * 唯一的例外是"整屏大图盖住内容"：百度网盘、百度地图这类开屏广告会把自己的广告层
     * 和背后的文件列表/地图并排挂在一起，用屏幕占比判断哪一层是主角。
     */
    private fun blockedByForm(
        service: AccessibilityService?,
        node: AccessibilityNodeInfo,
    ): Boolean {
        val now = SystemClock.elapsedRealtime()
        val cacheKey = "${node.packageName}/${node.windowId}"
        if (cacheKey == formCacheKey && now - formCacheAt < FORM_CACHE_MS) return formCacheValue
        val result = scanFormPage(service, node)
        formCacheKey = cacheKey
        formCacheAt = now
        formCacheValue = result
        return result
    }

    private fun scanFormPage(
        service: AccessibilityService?,
        node: AccessibilityNodeInfo,
    ): Boolean {
        val root: AccessibilityNodeInfo =
            runCatching { service?.rootInActiveWindow }.getOrNull()
                ?: upwardsRoot(node)
                ?: return false
        var hasInput = false
        var bigImage = false
        val screen = screenArea(service)
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < SCAN_LIMIT) {
            val current = stack.removeLast()
            visited++
            val className = runCatching { current.className?.toString() }.getOrNull().orEmpty()
            if (className.contains("EditText")) hasInput = true
            if (
                (className.contains("ImageView") ||
                    className.contains("VideoView") ||
                    className.contains("SurfaceView")) &&
                    !insideScroller(current)
            ) {
                val rect = Rect()
                if (runCatching { current.getBoundsInScreen(rect) }.isSuccess && !rect.isEmpty) {
                    if (rect.width().toLong() * rect.height() * 100 >= screen * 55) bigImage = true
                }
            }
            if (hasInput && bigImage) break
            val count = runCatching { current.childCount }.getOrDefault(0)
            for (i in 0 until minOf(count, 8)) {
                runCatching { current.getChild(i) }.getOrNull()?.let { stack.addLast(it) }
            }
        }
        return hasInput && !bigImage
    }

    /** 顺着 parent 往上找到根节点（拿不到服务实例时的兜底） */
    private fun upwardsRoot(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 40) {
            val parent = runCatching { current.parent }.getOrNull() ?: return current
            current = parent
            depth++
        }
        return current
    }

    private fun screenArea(service: AccessibilityService?): Long =
        runCatching {
                val metrics =
                    service?.resources?.displayMetrics
                        ?: android.content.res.Resources.getSystem().displayMetrics
                metrics.widthPixels.toLong() * metrics.heightPixels
            }
            .getOrDefault(0L)
}
