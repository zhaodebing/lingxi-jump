/*
 * 灵犀跳跃 —— 基于 gkd-kit/gkd 修改 (GPL-3.0-only)
 *
 * 灵犀喂养在「触发记录」里的身份。
 *
 * 引擎每次点完都往 action_log 写一条记录，subsId 用这个负数，
 * 记录页据此显示「灵犀喂养」而不是「规则已不存在」。
 */
package li.gkd.app.keyword

object KeywordSubscription {
    /** 负数，不会和线上订阅 id 冲突 */
    const val ID = -1000L

    const val NAME = "灵犀喂养"
}
