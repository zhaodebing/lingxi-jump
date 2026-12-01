/*
 * 灵犀跳跃 —— 基于 gkd-kit/gkd 修改 (GPL-3.0-only)
 *
 * 应用详情页里的「灵犀喂养」开关。
 *
 * 为什么只有一个开关：
 *   「只走订阅」= 灵犀喂养在这个应用不工作 → 就是关掉这个开关。
 *   「只喂灵犀」= 该应用的订阅规则不工作 → 在下面的规则列表里逐个关，
 *                  GKD 本来就有这个能力，不必在这里再造一个假选项。
 * 之前做过三态循环，其中两态因为字符串对不上而实际无效，已删除。
 */
package li.gkd.app.ui.subscription

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.settings.SettingsRepository

@Composable
fun AppChannelCard(appId: String) {
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    if (!store.keywordEnabled) return
    val enabled = store.keywordAppMode[appId] != "off"

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFFEFF6F1))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "灵犀喂养 · 这个应用",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF14241B),
            )
            Text(
                if (enabled) "已开启：灵犀也帮你找「跳过」等按钮" else "已关闭：只走下面的订阅规则",
                fontSize = 12.sp,
                color = Color(0xFF6B7C72),
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                "默认所有应用都开启；关掉它不影响订阅规则",
                fontSize = 11.sp,
                color = Color(0xFF8A9C92),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = { on ->
                SettingsRepository.updateSettings {
                    val map = it.keywordAppMode.toMutableMap()
                    if (on) map.remove(appId) else map[appId] = "off"
                    it.copy(keywordAppMode = map)
                }
            },
            colors =
                SwitchDefaults.colors(
                    checkedTrackColor = Color(0xFF1B713D),
                ),
        )
    }
}
