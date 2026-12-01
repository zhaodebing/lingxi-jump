/*
 * 灵犀跳跃 —— 基于 gkd-kit/gkd 修改 (GPL-3.0-only)
 *
 * 跨规则去重：同一个应用里，一条规则点成功之后的短时间内，别的规则不要再动手。
 *
 * 为什么需要：灵犀喂养做成内置订阅后，和订阅规则跑在同一个引擎里，但仍是两条独立规则。
 * 没有这一层，「灵犀点一次、订阅规则再补一次」的双击就会照旧发生。
 */
package li.gkd.app.matching

import android.os.SystemClock

object CrossRuleDedup {
    /** 一次点击之后，别的规则在这段时间内不要动手 */
    private const val HOLD_MS = 700L

    @Volatile private var lastAppId: String = ""
    @Volatile private var lastAt: Long = 0L

    fun blocked(appId: String): Boolean {
        if (appId.isEmpty()) return false
        val now = SystemClock.elapsedRealtime()
        return lastAppId == appId && now - lastAt < HOLD_MS
    }

    fun note(appId: String) {
        if (appId.isEmpty()) return
        lastAppId = appId
        lastAt = SystemClock.elapsedRealtime()
    }
}
