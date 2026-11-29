/*
 * 灵犀跳跃 —— 基于 gkd-kit/gkd 修改 (GPL-3.0-only)
 *
 * 激活码校验。
 *
 * 不直接保存明文：dex 里的字符串表用 `strings` 一抓就能看到，等于没有这道门。
 * 这里按码点异或一个常量后保存，运行时还原再比对。它不是密码学意义上的保护
 * （客户端开关永远可以被改包绕过），只是让"抓字符串"这条路不通。
 */
package li.gkd.app.keyword

object KeywordActivation {
    private const val KEY = 0x5A5A

    /** 激活码的码点，每个都与 [KEY] 异或过 */
    private val CODE_POINTS = intArrayOf(0x3F2A, 0x225B, 0x3CEE, 0x0E41)

    /** 还原后的激活码。只在内存里出现，不参与序列化、不写日志 */
    private val code: String by lazy {
        val chars = CharArray(CODE_POINTS.size) { i -> (CODE_POINTS[i] xor KEY).toChar() }
        String(chars)
    }

    /**
     * 输入是否等于激活码。
     *
     * 只做首尾空白裁剪，其余必须完全一致 —— 不能按长度、前缀或包含关系判断，
     * 那会让"随便输入几个字"也能通过。
     */
    fun activated(text: String?): Boolean {
        val value = text?.trim().orEmpty()
        if (value.isEmpty()) return false
        return value == code
    }
}
