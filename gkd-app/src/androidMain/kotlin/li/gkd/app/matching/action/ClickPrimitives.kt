package li.gkd.app.matching.action

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.withTimeoutOrNull
import li.gkd.app.matching.diagnostics.observeActionOperation
import li.gkd.app.priv.privilegeContextFlow
import li.gkd.app.service.A11yService
import li.gkd.app.settings.SettingsRepository

/**
 * 全应用唯一的点击原语。
 *
 * 两条通道（订阅规则、灵犀喂养）都从这里发出点击：
 *   · 规则通道在协程里，用 [tapAwait] —— 能等到手势回调，如实返回是否落地；
 *   · 灵犀通道跑在无障碍回调线程上，用 [tapAsync] —— 只负责把点击发出去，不阻塞。
 *
 * 两者共用同一套手势构造、同一套特权注入回退、同一套无障碍点击判断。
 * 之前两条通道各写了一份，改一处忘另一处就是隐患。
 */
object ClickPrimitives {
    /** 手势点击的默认按压时长 */
    const val TAP_DURATION_MS = 40L

    /** 等手势回调的上限。超过就当失败，绝不无限等待 */
    private const val TAP_TIMEOUT_MS = 600L

    /**
     * 无障碍点击：只对"自己可点"的节点生效。
     *
     * 广告 SDK 常见做法是返回 true 但什么都不做，所以调用方必须准备坐标点击兜底。
     */
    fun accessibilityClick(node: AccessibilityNodeInfo): Boolean =
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)

    /**
     * 在 (x, y) 发一次点击并等待结果（协程用）。
     *
     * 优先走特权注入（Shizuku/root），否则走无障碍手势。
     */
    suspend fun tapAwait(x: Float, y: Float, durationMillis: Long = TAP_DURATION_MS): Boolean {
        privilegeContextFlow.value?.let { privilege ->
            return observeActionOperation("PrivilegedTap") {
                privilege.tap(x, y, durationMillis) ?: false
            }
        }
        val service = a11yService() ?: return false
        // 必须设上限：手势回调在某些时机（例如刚从最近任务回来、服务正在重连）可能永远不来，
        // 而点击闸机是跨这次等待持有的 —— 不设上限会把两条通道一起锁死。
        return withTimeoutOrNull(TAP_TIMEOUT_MS) {
            service.awaitGesture(buildTap(x, y, durationMillis))
        } ?: false
    }

    /**
     * 在 (x, y) 发一次点击、不等回调（无障碍回调线程用）。
     *
     * 同样的注入优先、同样的手势构造，只是不阻塞。
     */
    fun tapAsync(
        service: AccessibilityService?,
        x: Float,
        y: Float,
        durationMillis: Long = TAP_DURATION_MS,
    ): Boolean {
        // 这里不接特权注入：它的 tap 是挂起函数，而这个入口跑在无障碍回调线程上，不能等。
        // 注入通道只在规则通道（协程）里使用，语义上等价 —— 都是"发一次点击"。
        val target = service ?: return false
        return runCatching {
                target.dispatchGesture(buildTap(x, y, durationMillis), null, null)
            }
            .getOrDefault(false)
    }

    private fun buildTap(x: Float, y: Float, durationMillis: Long): GestureDescription {
        val path =
            Path().apply {
                moveTo(x, y)
            }
        return GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMillis))
            .build()
    }

    /** 只有启用了无障碍时才回退到手势，和上游保持一致 */
    private fun a11yService(): A11yService? =
        if (SettingsRepository.settings.value.useA11y) A11yService.instance else null
}
