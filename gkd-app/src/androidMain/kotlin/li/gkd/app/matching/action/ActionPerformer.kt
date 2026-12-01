package li.gkd.app.matching.action

import li.gkd.app.data.publicBounds
import android.graphics.Rect
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import li.gkd.app.data.calc
import li.gkd.app.matching.diagnostics.MatchActionOperation
import li.gkd.app.matching.diagnostics.MatchActionTarget
import li.gkd.app.matching.diagnostics.MatchStage
import li.gkd.app.matching.diagnostics.diagnosticText
import li.gkd.app.matching.diagnostics.observeActionOperation
import li.gkd.app.model.ActionResult
import li.gkd.app.priv.privilegeContextFlow
import li.gkd.app.service.A11yService
import li.gkd.app.service.TrackService
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.subscription.PositionCalculationException
import li.gkd.app.subscription.PositionError
import li.gkd.app.subscription.RawSubscription
import li.gkd.app.util.ScreenUtils

private fun a11yGestureFallback(): A11yService? =
    if (SettingsRepository.settings.value.useA11y) A11yService.instance else null

/**
 * 所有动作的最后一步：把节点翻译成点击。
 *
 * 让灵犀喂养在同一个点上让路（单向让路：灵犀让规则，规则不让灵犀）。
 */
sealed class ActionPerformer(val action: String) {
    suspend fun perform(
        node: AccessibilityNodeInfo,
        locationProps: RawSubscription.LocationProps,
        captureInputs: Boolean = false,
        keywordRule: Boolean = false,
    ): ActionResult {
        return try {
            // 内置订阅（灵犀喂养）在信息流页面里会"看到文字就点"，先过防乱跳闸门
            if (
                keywordRule &&
                    !KeywordGuard.allow(
                        A11yService.instance,
                        node.packageName?.toString().orEmpty(),
                        null,
                        node,
                    )
            ) {
                return ActionResult(action, false)
            }
            recordTargetDiagnostics(node)
            // 其余情况按 GKD 原本的路径执行；落点记账在 clickXxxRaw 里、拿到闸机之后完成。
            performAction(node, locationProps, captureInputs)
        } catch (error: PositionCalculationException) {
            ActionResult(action, false, coordinateError = error.error)
        }
    }

    protected abstract suspend fun performAction(
        node: AccessibilityNodeInfo,
        locationProps: RawSubscription.LocationProps,
        captureInputs: Boolean,
    ): ActionResult

    private suspend fun recordTargetDiagnostics(node: AccessibilityNodeInfo) {
        currentCoroutineContext()[MatchActionOperation]?.let { context ->
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            context.diagnostics.record(
                context.operation.runId,
                MatchStage.Action,
                "action_target",
                rule = context.operation.rule,
                sessionId = context.operation.sessionId,
                actionTarget =
                    MatchActionTarget(
                        node.windowId,
                        node.packageName?.toString(),
                        node.viewIdResourceName,
                        bounds.left,
                        bounds.top,
                        bounds.right,
                        bounds.bottom,
                        node.isVisibleToUser,
                        text = node.text.diagnosticText(),
                    ),
            )
        }
    }

    data object ClickNode : ActionPerformer("clickNode") {
        override suspend fun performAction(
            node: AccessibilityNodeInfo,
            locationProps: RawSubscription.LocationProps,
            captureInputs: Boolean,
        ): ActionResult = clickNodeRaw(node, action)
    }

    data object ClickCenter : ActionPerformer("clickCenter") {
        override suspend fun performAction(
            node: AccessibilityNodeInfo,
            locationProps: RawSubscription.LocationProps,
            captureInputs: Boolean,
        ): ActionResult = clickCenterRaw(node, locationProps, captureInputs, action)
    }

    data object Click : ActionPerformer("click") {
        override suspend fun performAction(
            node: AccessibilityNodeInfo,
            locationProps: RawSubscription.LocationProps,
            captureInputs: Boolean,
        ): ActionResult {
            // 两次尝试要算同一次动作：都走同一个抢占，不能让第二次再去抢一遍页面
            if (node.isClickable) {
                val result = clickNodeRaw(node, action)
                if (result.result) {
                    return result
                }
            }
            return clickCenterRaw(node, locationProps, captureInputs, action)
        }
    }

    data object LongClickNode : ActionPerformer("longClickNode") {
        override suspend fun performAction(
            node: AccessibilityNodeInfo,
            locationProps: RawSubscription.LocationProps,
            captureInputs: Boolean,
        ): ActionResult = longClickNodeRaw(node, action)
    }

    data object LongClickCenter : ActionPerformer("longClickCenter") {
        const val LONG_DURATION = 500L

        override suspend fun performAction(
            node: AccessibilityNodeInfo,
            locationProps: RawSubscription.LocationProps,
            captureInputs: Boolean,
        ): ActionResult = longClickCenterRaw(node, locationProps, captureInputs, action)
    }

    data object LongClick : ActionPerformer("longClick") {
        override suspend fun performAction(
            node: AccessibilityNodeInfo,
            locationProps: RawSubscription.LocationProps,
            captureInputs: Boolean,
        ): ActionResult {
            if (node.isLongClickable) {
                val result = longClickNodeRaw(node, action)
                if (result.result) {
                    return result
                }
            }
            return longClickCenterRaw(node, locationProps, captureInputs, action)
        }
    }

    data object Back : ActionPerformer("back") {
        override suspend fun performAction(
            node: AccessibilityNodeInfo,
            locationProps: RawSubscription.LocationProps,
            captureInputs: Boolean,
        ): ActionResult {
            return ActionResult(
                action = action,
                result = performActionBack(),
            )
        }
    }

    data object None : ActionPerformer("none") {
        override suspend fun performAction(
            node: AccessibilityNodeInfo,
            locationProps: RawSubscription.LocationProps,
            captureInputs: Boolean,
        ): ActionResult {
            return ActionResult(
                action = action,
                result = true,
            )
        }
    }

    data object Swipe : ActionPerformer("swipe") {
        override suspend fun performAction(
            node: AccessibilityNodeInfo,
            locationProps: RawSubscription.LocationProps,
            captureInputs: Boolean,
        ): ActionResult {
            val rect = node.publicBounds()
            val swipeArg =
                locationProps.swipeArg
                    ?: return ActionResult(
                        action = action,
                        result = false,
                    )
            val screenSize = ScreenUtils.getSize()
            val startP = swipeArg.start.calc(rect, "swipeArg.start", captureInputs, screenSize)
            val endP = swipeArg.end?.calc(rect, "swipeArg.end", captureInputs, screenSize) ?: startP
            val startX = startP.first
            val startY = startP.second
            val endX = endP.first
            val endY = endP.second
            coordinateBoundsFailure(action, startP, "swipeArg.start", endP)?.let {
                return it
            }
            coordinateBoundsFailure(action, endP, "swipeArg.end")?.let {
                return it
            }
            TrackService.addSwipePosition(startX, startY, endX, endY, swipeArg.duration)
            val injected =
                privilegeContextFlow.value?.let { privilege ->
                    observeActionOperation("PrivilegedSwipe") {
                        privilege.swipe(startX, startY, endX, endY, swipeArg.duration)
                    }
                }
            return if (injected != null) {
                ActionResult(
                    action = action,
                    result = injected,
                    shell = true,
                    position = endX to endY,
                )
            } else {
                ActionResult(
                    action = action,
                    result =
                        a11yGestureFallback()
                            ?.awaitSwipe(
                                startX,
                                startY,
                                endX,
                                endY,
                                swipeArg.duration,
                            ) == true,
                    position = endX to endY,
                )
            }
        }
    }

    companion object {
        private val allSubObjects by lazy {
            arrayOf(
                ClickNode,
                ClickCenter,
                Click,
                LongClickNode,
                LongClickCenter,
                LongClick,
                Back,
                None,
                Swipe,
            )
        }

        fun getAction(action: String?): ActionPerformer {
            return allSubObjects.find { it.action == action } ?: Click
        }
    }
}

/** 目标自己点不动时，试它上面两层祖先（广告 SDK 常把可点区域放在父容器） */
private fun clickClickableAncestor(node: AccessibilityNodeInfo): Boolean {
    var current: AccessibilityNodeInfo? = node
    var depth = 0
    while (current != null && depth < 3) {
        val self: AccessibilityNodeInfo = current
        if (runCatching { self.isClickable == true }.getOrDefault(false)) {
            if (runCatching { self.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    .getOrDefault(false)
            ) {
                return true
            }
        }
        current = runCatching { self.parent }.getOrNull()
        depth++
    }
    return false
}

/** 把落在状态栏里的落点往下挪到按钮范围内（最多挪到按钮底部之上） */
private fun clampBelowStatusBar(node: AccessibilityNodeInfo, y: Float): Float {
    val barHeight = statusBarHeightPx()
    if (barHeight <= 0 || y >= barHeight) return y
    val rect = Rect()
    val ok = runCatching { node.getBoundsInScreen(rect) }.isSuccess && !rect.isEmpty
    val lowest = if (ok) (rect.bottom - 4).toFloat() else Float.MAX_VALUE
    val target = (barHeight + 6).toFloat()
    return if (target <= lowest) target else minOf(lowest, barHeight + 2f)
}

/**
 * 状态栏底边（像素）。
 *
 * 三个来源依次尝试，全都失败才返回 0：
 *   1. 系统资源 status_bar_height（多数 ROM 有）
 *   2. WindowInsets 的 statusBars()（靠 cutout/insets 拿）
 *   3. 兜底：按屏幕高度估一个（1.5% 左右，1080p 约 16px 起步），宁可多挪一点
 * 返回 0 会让"落点被状态栏吃掉"这个判断失效 —— 百度网盘的跳过就会一直点不中。
 */
private fun statusBarHeightPx(): Int {
    runCatching {
            val res = android.content.res.Resources.getSystem()
            val id = res.getIdentifier("status_bar_height", "dimen", "android")
            if (id > 0) {
                val px = res.getDimensionPixelSize(id)
                if (px > 0) return px
            }
        }
        .onFailure { }
    runCatching {
            val app = A11yService.instance?.applicationContext ?: return@runCatching
            val dm = app.resources.displayMetrics
            // 粗略估：状态栏一般占屏幕高的 3%~5%，取 4%（1080p ≈ 96px，实际多数 90~130px）
            val guess = (dm.heightPixels * 0.04f).toInt()
            if (guess > 0) return guess
        }
        .onFailure { }
    return 0
}

// ---------------------------------------------------------------- 原始动作
// 这些是"发出一次点击"，不是"决定要不要点"。

private suspend fun clickNodeRaw(node: AccessibilityNodeInfo, action: String): ActionResult {
    TrackService.addA11yNodePosition(node)
    val result =
        observeActionOperation("AccessibilityNodeInfo.performAction:CLICK") {
            ClickPrimitives.accessibilityClick(node)
        }
    return ActionResult(action = action, result = result)
}

private suspend fun clickCenterRaw(
    node: AccessibilityNodeInfo,
    locationProps: RawSubscription.LocationProps,
    captureInputs: Boolean,
    action: String,
): ActionResult {
    val position = calculateActionPosition(node, locationProps, captureInputs)
    val (x, y) = position
    coordinateBoundsFailure(action, position, "position")?.let {
        return it
    }
    TrackService.addXyPosition(x, y)
    val durationMillis = ViewConfiguration.getTapTimeout().toLong()

    // 关键：广告 SDK 多数只认真实触摸。无障碍点击虽然能"穿透"状态栏，
    // 但它返回成功 ≠ 广告真的关掉了 —— 于是我们记一条"已跳过"，广告却还在，
    // 只能等下一次补探再来，表现就是"每 7 秒重试一次、始终慢"。
    //
    // 所以策略是：**只要能发出真实触摸，就一定发真实触摸**，落点挪到按钮
    // 可见区域（状态栏以下）的中心；只有当按钮整块都被状态栏盖住时才用无障碍点击。
    val rect = android.graphics.Rect()
    runCatching { node.getBoundsInScreen(rect) }
    val barBottom = statusBarHeightPx()
    val visibleTop: Float =
        if (rect.isEmpty) y else maxOf(rect.top.toFloat(), barBottom.toFloat())
    val visibleHeight: Float =
        if (rect.isEmpty) Float.MAX_VALUE else rect.bottom.toFloat() - visibleTop

    val result =
        if (visibleHeight >= 8) {
            // 按钮有一部分露在状态栏下面：把落点挪到那块可见区域的正中，发真实触摸
            val tapY: Float =
                if (rect.isEmpty) {
                    y
                } else {
                    (visibleTop + rect.bottom.toFloat()) / 2f
                }
            val tapX: Float =
                if (rect.isEmpty) {
                    x
                } else {
                    (rect.left + rect.right).toFloat() / 2f
                }
            // 落点若被状态栏挡住，tapY 已经挪到可见区中心
            ClickPrimitives.tapAwait(tapX, tapY, durationMillis)
        } else {
            // 整块都被盖住：只能靠无障碍点击把事件直接投给节点
            val a11yOk =
                runCatching { ClickPrimitives.accessibilityClick(node) }.getOrDefault(false) ||
                    runCatching { clickClickableAncestor(node) }.getOrDefault(false)
            a11yOk
        }
    return ActionResult(action = action, result = result, position = x to y)
}

private suspend fun longClickNodeRaw(node: AccessibilityNodeInfo, action: String): ActionResult {
    TrackService.addA11yNodePosition(node)
    return ActionResult(
        action = action,
        result =
            observeActionOperation("AccessibilityNodeInfo.performAction:LONG_CLICK") {
                    node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                }
                .apply {
                    if (this) {
                        delay(ActionPerformer.LongClickCenter.LONG_DURATION.milliseconds)
                    }
                },
    )
}

private suspend fun longClickCenterRaw(
    node: AccessibilityNodeInfo,
    locationProps: RawSubscription.LocationProps,
    captureInputs: Boolean,
    action: String,
): ActionResult {
    val position = calculateActionPosition(node, locationProps, captureInputs)
    val (x, y) = position
    // 某些系统的 ViewConfiguration.getLongPressTimeout() 返回 300 , 这将导致触发普通的 click 事件
    coordinateBoundsFailure(action, position, "position")?.let {
        return it
    }
    TrackService.addXyPosition(x, y)
    return ActionResult(
        action = action,
        result =
            privilegeContextFlow.value?.let { privilege ->
                observeActionOperation("PrivilegedLongPress") {
                    privilege.tap(x, y, ActionPerformer.LongClickCenter.LONG_DURATION)
                }
            } ?: (a11yGestureFallback()
                ?.awaitSwipe(x, y, x, y, ActionPerformer.LongClickCenter.LONG_DURATION) == true),
        position = x to y,
    )
}

private fun calculateActionPosition(
    node: AccessibilityNodeInfo,
    locationProps: RawSubscription.LocationProps,
    captureInputs: Boolean,
): Pair<Float, Float> {
    val rect = node.publicBounds()
    return locationProps.position?.calc(rect, captureInputs = captureInputs)
        ?: (((rect.right + rect.left) / 2f) to ((rect.bottom + rect.top) / 2f))
}

private fun coordinateBoundsFailure(
    action: String,
    position: Pair<Float, Float>,
    field: String,
    resultPosition: Pair<Float, Float> = position,
): ActionResult? =
    if (ScreenUtils.contains(position.first, position.second)) null
    else
        ActionResult(
            action = action,
            result = false,
            position = resultPosition,
            coordinateError = PositionError(field, "COORDINATE_OUT_OF_BOUNDS"),
        )
