package li.gkd.app.matching.action

import li.gkd.app.data.publicBounds
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import li.gkd.app.data.calc
import li.gkd.app.matching.SkipDispatcher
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
 * 所有动作的最后一步。
 *
 * 真正执行动作只有一处：[SkipDispatcher]。这一层只负责"把节点翻译成点击"，
 * 跨通道去重（别条通道正在点/刚点过同一个点）在里面，同一个来源连点一律放行。
 */
sealed class ActionPerformer(val action: String) {
    /**
     * 是否算一次"这个页面的处理"。
     * `none` 不碰屏幕（只记账），进入门禁只会平白挡住另一条通道，所以不参与。
     */
    open val claimsPage: Boolean = true

    suspend fun perform(
        node: AccessibilityNodeInfo,
        locationProps: RawSubscription.LocationProps,
        captureInputs: Boolean = false,
        source: String = SkipDispatcher.SOURCE_RULE,
    ): ActionResult {
        return try {
            val target = SkipDispatcher.targetOf(node, source)
            // 另一条通道刚点过这个应用，而规则手里的还是点击前那棵树：
            // 广告被关掉后同一个节点可能已经指向别的东西（腾讯视频：原来的「跳过」
            // 位置变成了「学习时刻」）。refresh() 拿最新树核对一次，没了就放弃。
            // 注意：只看"别的通道"，同一通道（其他规则/多步动作）不受影响。
            if (SkipDispatcher.handledByOther(target.appId, source) && !node.isStillLive()) {
                ActionResult(action, false, blockedByOther = true)
            } else {
                recordTargetDiagnostics(node)
                if (!claimsPage) {
                    performAction(node, locationProps, captureInputs)
                } else {
                    var executed: ActionResult? = null
                    val outcome =
                        SkipDispatcher.dispatch(target) {
                            val result = performAction(node, locationProps, captureInputs)
                            executed = result
                            result.result
                        }
                    when (outcome) {
                        SkipDispatcher.Result.Blocked -> ActionResult(action, false, blockedByOther = true)
                        SkipDispatcher.Result.Failed -> ActionResult(action, false)
                        SkipDispatcher.Result.Dispatched ->
                            executed ?: ActionResult(action, false)
                    }
                }
            }
        } catch (error: PositionCalculationException) {
            ActionResult(action, false, coordinateError = error.error)
        }
    }

    protected abstract suspend fun performAction(
        node: AccessibilityNodeInfo,
        locationProps: RawSubscription.LocationProps,
        captureInputs: Boolean,
    ): ActionResult

    private fun AccessibilityNodeInfo.isStillLive(): Boolean =
        runCatching { refresh() && isVisibleToUser }.getOrDefault(false)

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
        override val claimsPage = false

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

// ---------------------------------------------------------------- 原始动作
// 这些是"发出一次点击"，不是"决定要不要点"。抢占与落点判定都在 SkipDispatcher 里。

private suspend fun clickNodeRaw(node: AccessibilityNodeInfo, action: String): ActionResult {
    TrackService.addA11yNodePosition(node)
    return ActionResult(
        action = action,
        result =
            observeActionOperation("AccessibilityNodeInfo.performAction:CLICK") {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            },
    )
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
    return ActionResult(
        action = action,
        result =
            privilegeContextFlow.value?.let { privilege ->
                observeActionOperation("PrivilegedTap") {
                    privilege.tap(x, y, durationMillis)
                }
            }
                ?: run {
                    val service = a11yGestureFallback() ?: return@run false
                    val gestureDescription = GestureDescription.Builder()
                    val path = Path()
                    path.moveTo(x, y)
                    gestureDescription.addStroke(
                        GestureDescription.StrokeDescription(
                            path,
                            0,
                            durationMillis,
                        ),
                    )
                    service.awaitGesture(gestureDescription.build())
                },
        position = x to y,
    )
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
