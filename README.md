# 灵犀跳跃

<p align="center">
  <img src="docs/icon.png" width="120" alt="灵犀跳跃" />
</p>

<p align="center">
  开屏广告跳过工具 · 内置词表开箱即用 · 兼容 GKD 订阅规则<br />
  <sub>An open-source Android app that skips launch ads — built-in word list, GKD subscription rules, one click outlet.</sub>
</p>

<p align="center">
  <a href="https://github.com/zhaodebing/lingxi-jump/releases/latest"><img src="https://img.shields.io/github/v/release/zhaodebing/lingxi-jump?style=flat-square&color=3ddc84" alt="release" /></a>
  <a href="https://github.com/zhaodebing/lingxi-jump/releases"><img src="https://img.shields.io/github/downloads/zhaodebing/lingxi-jump/total?style=flat-square" alt="downloads" /></a>
  <a href="https://github.com/zhaodebing/lingxi-jump/stargazers"><img src="https://img.shields.io/github/stars/zhaodebing/lingxi-jump?style=flat-square" alt="stars" /></a>
  <a href="https://www.gnu.org/licenses/gpl-3.0.html"><img src="https://img.shields.io/badge/license-GPL--3.0--only-green?style=flat-square" alt="license" /></a>
</p>

<p align="center">
  <a href="https://github.com/zhaodebing/lingxi-jump/releases/latest">下载</a> ·
  <a href="docs/index.html">落地页</a> ·
  <a href="#常见问题">常见问题</a> ·
  <a href="#从源码构建">从源码构建</a>
</p>

---

## 它是什么

灵犀跳跃专注于一件事：**应用启动时的那三秒**。

打开应用 → 出现开屏广告 → 广告消失，页面直接进入内容。它不追求"什么都能点"，
只把这条路径做短、做稳，并且不在后台偷偷耗电。

两条通道并行工作，最后都经过同一个点击出口：

```
无障碍事件 ─┬─→ 灵犀喂养（内置词表，文本索引）
            └─→ 订阅规则（GKD 选择器）
                        │
                        ▼
              SkipDispatcher（唯一点击出口）
                 跨通道去重 · 同通道零等待
                        │
                        ▼
              点击（触摸 / 无障碍点击，按应用记忆）
                        │
                        ▼
              触发记录（与订阅规则同一条时间线）
```

## 三个能力

**灵犀喂养** · 不需要任何订阅。用系统文本索引（`findAccessibilityNodeInfosByText`）
一次跨进程调用拿到候选，再按归一化后的文字判断是不是跳过按钮：

| 屏上文字 | 归一化后 | 判定 |
|---|---|---|
| `跳过 5` | `跳过` | ✓ |
| `跳过(3)` | `跳过` | ✓ |
| `5s 跳过` | `跳过` | ✓ |
| `5秒后跳过` | `跳过` | ✓ |
| `跳过广告领奖励` | `跳过广告领奖励` | ✗ |

命中之后还有一道**整页否决**：页面里出现 `RecyclerView` / `ListView` / `WebView` /
`ScrollView` / `EditText` 这类容器，就整页不处理 —— 信息流里的「跳过」通常是内容的一部分。
唯一的例外是"广告盖在内容之上"（≥55% 屏幕的图片/视频，且不在列表容器里），那是开屏广告的常见形态。

**订阅规则** · 继承 GKD 的选择器、订阅、`actionMaximum` / `actionCd` / `actionDelay`、
触发记录、手动测试。上游的规则原样生效。

**一个点击出口** · 所有动作只有一个地方真正执行。门禁只做跨通道去重：

| 情况 | 处理 |
|---|---|
| 别的通道正在点同一个「应用+界面」 | 让路（只覆盖点击真正在飞的那几毫秒） |
| 别的通道 700ms 内、90px 内点过同一个点 | 让路（广告已关、规则还拿着旧坐标） |
| **同一个通道**（不管第几条规则、第几步） | **一律放行，零等待** |

## 和别的方案比

| 方案 | 要 root | 要配规则 | 免订阅可用 | 后台耗电 |
|---|---|---|---|---|
| Xposed / LSPosed 模块 | 要 | 否 | 是 | 低 |
| 纯订阅规则（如 GKD） | 否 | **要** | 否 | 低 |
| **灵犀跳跃** | 否 | 可选 | **是** | 低（无轮询、无服务） |

## 为什么快

| 环节 | 通常实现 | 这里 |
|---|---|---|
| 找节点 | 遍历整棵树逐个读属性 | 系统文本索引，一次调用拿到候选 |
| 节点读取 | 每读一个属性跨一次线程 | 整段求值只跨一次线程 |
| 属性读取 | 每条规则重新跨进程读同一棵树 | 一轮查询内共享属性快照 |
| 首次探测 | 等第一个无障碍事件 | 进入应用后 80 / 260 / 520 / 900 / 1400 ms 主动补探 |
| 事件合流 | 统一 100 ms | 开屏期 32 ms，稳态 100 ms |
| 多步规则 | 第二枪被当成另一个通道而排队 | 同一通道背靠背（123ms 间隔原样保留） |

两条底线：文本索引扑空时会回退整树遍历（覆盖率不变）；跨通道只挡"同一颗按钮/同一个落点"，
不同位置从不互相拦（误伤为零）。

## 为什么不费电

- **整树兜底只在开屏窗口**：进入应用 6 秒后只走文本索引，不再为"这一页有没有跳过按钮"扫描上百个节点。
- **事件分档节流**：开屏期 120ms 一次，稳态 400ms 一次。
- **缓存**：窗口根节点 250ms、桌面包名、状态栏高度、一轮查询内的节点属性。
- **没有常驻轮询**：无 WakeLock、无前台服务、无网络请求。没有事件就没有工作。
- **整页否决**：信息流页面直接放弃，既是省电也是防误触。

## 安装

1. 下载 [最新版 APK](https://github.com/zhaodebing/lingxi-jump/releases/latest)，允许「安装未知来源应用」后安装；
2. 打开应用，按引导开启无障碍服务；
3. 在「灵犀喂养」输入激活码，或在订阅里添加规则。

覆盖安装即可升级，设置与规则都会保留。

喜欢自动更新的话，用 Obtainium 订阅这个仓库，之后有新版本它会自己装：

```text
obtainium://add/https://github.com/zhaodebing/lingxi-jump
```

**签名证书 SHA-256**

```
b5e3158499cee7108b5f1193f29b67ae15a4d0d31217c9ab508fa0a9cf3365a3
```

升级前可以用 `apksigner verify --print-certs` 核对，签名不一致的包不要装。

## 常见问题

**需要 root 吗？** 不需要，只需要无障碍服务。

**会上传数据吗？** 不会。没有账号、没有埋点、没有网络请求；触发记录只写在本机数据库。

**会不会误点信息流？** 见上面的「整页否决」。另外还有三道闸：只在应用进入前台后的一段时间内动作、
手指按住屏幕 750ms 内不动手、同一颗按钮 2.5 秒内不重复点。

**和 GKD 冲突吗？** 包名 `com.lingxi.jump`，可以共存；但两边都去点同一个按钮没有意义，建议二选一。

**能跳过哪些广告？** 应用启动时的开屏广告，以及文字为「跳过 / 关闭广告」这类的浮层。
视频前贴片、信息流内嵌广告不在范围内。

## 从源码构建

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew :gkd-android:assembleGkdRelease
```

产物在 `gkd-android/build/outputs/apk/gkd/release/`。

签名（v1 关闭，v2/v3 由 apksigner 生成）：

```bash
zipalign -f -P 16 4 app-release.apk aligned.apk
apksigner sign --ks release.jks --ks-key-alias lingxi \
  --v1-signing-enabled false --out lingxi.apk aligned.apk
```

> 仓库里的 `androidHostTest` 依赖一个已被裁剪的模块，目前**编译不过**，所以没有可跑的回归测试。
> 改动验证方式是编译 + 人工复核 + 真机。

## 许可与致谢

- 本项目基于 [gkd-kit/gkd](https://github.com/gkd-kit/gkd) 修改，遵循 **GPL-3.0-only**。
- 选择器引擎、订阅体系、无障碍读取层来自上游，在此致谢。
- 仅供学习交流，**禁止用于商业或非法用途**。

## 如果它帮你省了时间

点个 ⭐ 能让更多人看到；转发给同样被开屏广告烦的人，比什么都管用。

- 落地页（适合分享）：https://zhaodebing.github.io/lingxi-jump/
- 后面打算做什么：[ROADMAP.md](ROADMAP.md)
- 一键发微博：https://service.weibo.com/share/share.php?url=https%3A%2F%2Fzhaodebing.github.io%2Flingxi-jump%2F&title=%E7%81%B5%E7%8A%80%E8%B7%B3%E8%B7%83%20%C2%B7%20%E5%AE%89%E5%8D%93%E5%BC%80%E5%B1%8F%E5%B9%BF%E5%91%8A%E8%B7%B3%E8%BF%87%EF%BC%8C%E5%85%8D%20root%20%E4%B8%8D%E8%81%94%E7%BD%91
