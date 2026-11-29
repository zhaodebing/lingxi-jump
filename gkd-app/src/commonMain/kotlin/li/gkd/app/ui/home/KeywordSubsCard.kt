/*
 * 灵犀跳跃 —— 基于 gkd-kit/gkd 修改 (GPL-3.0-only)
 *
 * 「规则包」列表里的第一张卡：灵犀喂养。
 *
 * 外观完全照搬 GkSubsItemCard：
 *   外层 Card + RoundedCornerShape(16.dp) + LxColor.Card
 *   Row(padding 8.dp) / 标题 15sp Medium / 副标题 labelSmall
 * 只是内容换成"是否已激活"，点击进入激活码页。
 */
package li.gkd.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.keyword.KeywordActivation
import li.gkd.app.settings.SettingsRepository

@Composable
fun KeywordSubsCard(onOpen: () -> Unit) {
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    // 只有"码正确"才算解锁；开关只是开关，不能替用户填码
    val unlocked = KeywordActivation.activated(store.keywordText)
    val enabled = unlocked && store.keywordEnabled
    val subtitle =
        when {
            enabled -> "已开启 · 内置词表"
            unlocked -> "已激活 · 当前关闭"
            else -> "未激活 · 点击填写激活码"
        }

    Card(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clickable { onOpen() },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = LxColor.Card),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(8.dp).heightIn(min = 68.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(start = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "灵犀喂养",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style =
                        MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = LxColor.TextMain,
                        ),
                )
                Text(
                    text = subtitle,
                    maxLines = 1,
                    softWrap = false,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            color = LxColor.TextSub,
                        ),
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = { on ->
                    if (unlocked) {
                        SettingsRepository.updateSettings { it.copy(keywordEnabled = on) }
                    } else {
                        // 没解锁：点开关等于"去填激活码"，绝不代填
                        onOpen()
                    }
                },
                colors =
                    SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                        checkedTrackColor = LxColor.Green,
                    ),
            )
        }
    }
}
