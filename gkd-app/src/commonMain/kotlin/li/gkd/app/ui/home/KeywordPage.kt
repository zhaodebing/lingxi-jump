/*
 * 灵犀跳跃 —— 基于 gkd-kit/gkd 修改 (GPL-3.0-only)
 *
 * 灵犀喂养页。
 *
 * 现在输入框里填的不是关键词，而是**激活码**：
 *   · 填对 → 启用内置词表（跳过 / 跳過 / 略過 / 关闭广告 / Skip…）
 *   · 填错或留空 → 完全不动作
 */
package li.gkd.app.ui.home

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import li.gkd.app.keyword.KeywordActivation
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel

@Composable
fun KeywordPage() {
    val mainVm = MainViewModel.requireCurrent()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    var draft by remember { mutableStateOf(store.keywordText) }
    var showAccount by remember { mutableStateOf(false) }

    LaunchedEffect(draft) {
        if (draft == store.keywordText) return@LaunchedEffect
        delay(500)
        SettingsRepository.updateSettings { it.copy(keywordText = draft) }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (draft != SettingsRepository.settings.value.keywordText) {
                SettingsRepository.updateSettings { it.copy(keywordText = draft) }
            }
        }
    }

    val activated = KeywordActivation.activated(draft)

    LxPage(title = "灵犀喂养", onBack = mainVm.navigator::pop) {
        LxGroup(null) {
            LxSwitchRow(
                title = "灵犀喂养（全局）",
                // 码不对时开关不可能是"开着"：引擎本来就要求码正确才会动作
                checked = activated && store.keywordEnabled,
                subtitle =
                    when {
                        activated && store.keywordEnabled ->
                            "已开启 · 对所有应用生效，个别应用可在应用页单独关"
                        activated -> "已激活 · 当前关闭（全局不参与）"
                        draft.isBlank() -> "未激活：填对激活码后，才会在所有应用上生效"
                        else -> "激活码不对，请检查后重试"
                    },
                onText = "开着",
                offText = "关着",
            ) { on ->
                if (activated) {
                    SettingsRepository.updateSettings { it.copy(keywordEnabled = on) }
                }
            }
        }

        LxGroup("激活码") {
            OutlinedTextField(
                value = draft,
                // 激活码只有 4 个字符，限制长度免得粘进来一大段
                onValueChange = { if (it.length <= 32) draft = it },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .height(84.dp),
                textStyle = androidx.compose.material3.LocalTextStyle.current.copy(fontSize = 16.sp),
                placeholder = { Text("在这里输入激活码", fontSize = 15.sp, color = LxColor.Foot) },
            )
            Text(
                if (activated) "已激活 · 内置词表已生效"
                else "输入激活码后才会启用；填错不生效",
                fontSize = 12.sp,
                color = if (activated) LxColor.Green else LxColor.TextSub,
                fontWeight = if (activated) FontWeight.Medium else FontWeight.Normal,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp),
            )
            Text(
                "微信关注公众号「趣味暖心」，回复「激活码」获取",
                fontSize = 12.sp,
                color = LxColor.Green,
                fontWeight = FontWeight.Medium,
                modifier =
                    Modifier
                        .padding(start = 12.dp, top = 8.dp, bottom = 12.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showAccount = true }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
            )
            if (showAccount) {
                Text(
                    "公众号名称：趣味暖心",
                    fontSize = 11.sp,
                    color = LxColor.Foot,
                    modifier = Modifier.padding(start = 16.dp, bottom = 10.dp),
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        LxNote("订阅规则自己会跑，两边互不影响。")

    }
}
