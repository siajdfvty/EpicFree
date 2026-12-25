# Epic 喜加一（EpicFree）

Android 小工具：自动领取 Epic Games Store 每周的免费内容（「喜加一」）——包括**电脑游戏**、**安卓手游**和**其他限免礼包 / 附加内容**。纯 Java + 原生 WebView 实现，**不依赖 Gradle、不依赖任何第三方库、没有自建服务器**，安装包只有 100 多 KB。

## 应用截图

<p align="center">
  <img src="docs/screenshots/main.webp" alt="Epic 喜加一主页：账号状态、一键领取、本期免费内容" width="280">
  <img src="docs/screenshots/history.webp" alt="历史限免：已入库、没接住、同步 Epic 订单库" width="280">
</p>

## 功能

- **一键领取 / 定时自动领取**：内嵌桌面版 WebView 打开免费内容页面，自动走「获取 → 添加到库 → 订单确认」流程；每天 00:07 / 12:07 后台定时检查，周五上新即领、中午补漏。脚本只对 0 元订单动手，看到付费按钮或非 0 金额会立刻停手。
- **主页手动刷新**：点「本期免费内容」右侧的「刷新」会忽略 10 分钟缓存立刻重拉（电脑接口 + 手游 / 礼包探测），刷新中按钮显示「刷新中…」，成功提示已刷新，失败保留上次结果并写明原因。
- **「领取 / 不领取」可切换 + 批量操作**：每行右侧的胶囊点一下就在「领取 / 不领取」间切换，设为不领取的会被自动领取跳过、之后随时点回；长按任意游戏进入批量选择，行首出现勾选框，底部批量栏可 全选 / 取消 / 批量恢复领取 / 批量设为不领取（已入库、未开始的行不参与）。已入库显示绿色，没领到的直接写明原因，点整行可打开商城页自己领。
- **三类免费内容一网打尽**：
  - 电脑游戏：Epic 公开免费游戏接口 + 商品页领取流程；
  - 安卓手游：隐藏 WebView 在 Epic 商店页同源请求移动端发现接口，取本周手游（如 Calico），自动走手游直达结算链接下单；
  - 其他限免：从商店免费页的 `storefrontDiscover` 抓「加码好礼」礼包 / DLC（Discord Nitro、糖豆人舒心圣代、火之石节日赠礼、Idle Champions 等），自动领取，国区受限的会标注「国区账号可能不可领」并在领取时快速跳过。
- **多账号与切换账号**：领取记录、已入库记录按账号分开保存；主页「切换账号」可切换已保存账号（清 Cookie 后重新登录）、登录新账号或退出登录。未登录 / 清除登录后不会再误报「都已领取过」，未登录点一键领取会直接提示并打开登录页。
- **购物车异常快速处理**：结算时遇到 Epic「您的购物车遇到了问题，我们无法完成购买」会立刻识别并提示清空购物车过期商品后再试，不再干等超时。
- **通知提醒**：领到 / 未完成 / 需要人工验证 / 发现新一期免费游戏（同一款只提醒一次，自动领取不开也会检查上新）、一键发送测试通知。
- **游戏封面**：主页、领取页、历史页的列表都带封面缩略图（内存 + 磁盘缓存）。
- **自动过人机验证**：识别 hCaptcha「我是人类」复选框 / Cloudflare Turnstile 复选框，并用真实触摸事件（`MotionEvent` 注入 WebView）自动去点（最多 3 次，每次间隔 ≥5 秒）；图片点选类挑战会在页面里提示由你手动完成，完成前不点任何结算按钮。后台运行时通过几乎全透明的悬浮窗让页面正常排版。
- **历史限免 & 我错过了哪些**：内置 2018 年至今 836 条 Epic 限免记录（电脑游戏 737 条 + 安卓手游 99 条，按月份分组、带封面和日期，手游条目带「· 安卓手游」）；点「同步我的 Epic 库」读取你自己的 Epic 订单历史，把历史清单标成绿色「已入库」/ 红色「没接住」，顶部按年统计「今年送了 N 款、已入库 A 款、没接住 B 款」，支持 全部 / 没接住 / 已入库 筛选。
- **领取结果可回看**：通知和主页「上次运行」都能打开结果详情，已领取 / 已入库 / 没领取分组展示，每条带封面、未领取原因，并可点击进入对应商城页；没领到的条目可单独手动领取。
- **卡住自动恢复**：领取页长时间停在等待按钮 / 加载状态时会自动刷新当前页面（每项最多 2 次），也可以随时点「刷新页面」手动重载；领取过程、日志和浏览器界面保持可见，需要人机验证时可直接手动接管。
- **历史限免可跳转商城**：历史列表条目可点击打开商城商品页；老条目没有固定商品链接时使用商店搜索页兜底。领取结束后会同步 Epic 订单库，历史页按固定间隔刷新在线列表。
- **崩溃可查**：万一闪退，堆栈会写到 App 私有目录的 `crash.log`（超过 64KB 先清空），下次打开主页在日志区显示「上次异常退出」和最后几行调用栈。
- **浅色 / 深色自动适配**：界面配色、状态栏图标、桌面图标（深蓝底白蝴蝶结 ↔ 浅蓝底蓝蝴蝶结）全部跟随系统深色模式切换；另带 Android 13+ 单色主题图标。

## 下载

- 安装包在 **[Releases](../../releases/latest)** 页面：下载 `EpicFree-v1.5.apk` 安装即可（Android 8.0+）。
- 当前版本：**v1.5**（versionCode 18），约 158 KB（162,025 字节）。
- APK SHA-256：`cfc9dce63a5e21892469fd575df388eb5b7b6bf3a851e6600e5e9f6d8c81f745`
- APK 签名证书 SHA-256：`766b2f297f6adca9e2af5712f0ea1833f76bedf9956c3bd0f25a067cb7684885`（后续版本同证书覆盖升级）

### 国内直连下载（GitHub 打不开时）

以下链接与 Releases 里的安装包完全相同（SHA-256 见上），下载后校验再安装：

- jsDelivr CDN（国内可直连，已同步到 v1.5，与上面的包字节一致）：
  - https://testingcf.jsdelivr.net/gh/siajdfvty/EpicFree@assets/EpicFree-v1.5.apk
  - https://fastly.jsdelivr.net/gh/siajdfvty/EpicFree@assets/EpicFree-v1.5.apk
- 第三方 GitHub 加速代理（公益服务，不保证长期稳定，失效就换下一个）：
  - https://gh-proxy.com/https://github.com/siajdfvty/EpicFree/releases/download/v1.5/EpicFree-v1.5.apk
  - https://gh-proxy.org/https://github.com/siajdfvty/EpicFree/releases/download/v1.5/EpicFree-v1.5.apk
  - https://ghproxy.imciel.com/https://github.com/siajdfvty/EpicFree/releases/download/v1.5/EpicFree-v1.5.apk
  - https://xsadwsd.kdns.fr/https://github.com/siajdfvty/EpicFree/releases/download/v1.5/EpicFree-v1.5.apk
  - https://fastgit.cc/https://github.com/siajdfvty/EpicFree/releases/download/v1.5/EpicFree-v1.5.apk

> 系统可能提示「未备案 / 有风险」，这是自签名个人作品的正常提示，选「继续安装」即可；所有源码都在本仓库，可自行审阅或重新构建。

## 使用说明

完整图文步骤见 **[docs/使用说明.md](docs/使用说明.md)**，包含：首次登录与权限配置（通知 / 电池优化 / 悬浮窗 / OriginOS 后台放行）、日常领取、切换账号 / 多账号、人机验证行为、购物车异常处理、通知一览、历史限免与同步原理、失效场景等。

简要三步：

1. 打开 App → 「登录 Epic / 打开商店」登录自己的 Epic 账号（Cookie 只保存在手机 App 私有存储里）。
2. 主页打开「自动领取」开关，按提示允许通知、忽略电池优化；需要后台自动勾选验证框再开「悬浮窗权限」。
3. 想随时领就点「一键领取已选内容（N 个）」（会自动跳过的已入库、设为「不领取」的条目）；想换号点「切换账号」；想看历史就点「历史限免 · 看看我错过了哪些 →」，再点「同步我的 Epic 库」。

## 自己构建

不需要 Gradle，`build.ps1` 直接调用 Android 构建链：`aapt2 → javac → d8 → zipalign → apksigner`。

环境要求：

- Windows + PowerShell 7（`pwsh`）
- JDK 17
- Android SDK：`platforms/android-34/android.jar`、`build-tools/34.0.0`

```powershell
# 在仓库根目录执行；成品默认输出到仓库根 Epic喜加一.apk
pwsh -NoProfile -File .\android\build.ps1 -Sdk "C:\path\to\android-sdk" -Jdk "C:\path\to\jdk-17"
```

- 仓库**不包含**作者的签名证书：`android\build.ps1` 首次运行会在临时目录自动生成一张新证书并保存到 `android\keystore\epicfree.jks`（已在 `.gitignore` 中忽略）。用自己证书打出的 APK 与 Releases 里的包签名不同，**不能覆盖安装**，请先卸载旧版再装。
- 想用自己的证书覆盖升级：准备好自己的 keystore，按 `build.ps1` 顶部的 `$ksPass` / `$ksAlias` 约定放进 `android\keystore\epicfree.jks` 即可。

### 更新历史限免数据

历史清单打包在 `android\assets\free_history.json`（紧凑数组 `[标题, 开始毫秒, 结束毫秒, 封面URL, 类型]`，类型 `0` = 电脑游戏，`1` = 安卓手游）。

```powershell
pwsh -NoProfile -File .\tools\build_history.ps1
```

脚本会重新抓公开整理的 Epic 历年免费游戏档案（framesgames.com 的电脑版表 + 第 10 张安卓手游表，按类型分别计算结束日期），手工补上最近两天和本期手游，并用 `tools\history_cache.json` 里缓存的 Steam appid 补齐封面；没命中的标题会再查一次 Steam 商店搜索接口。

## 目录结构

```
├─ android/                 安卓工程（纯 Java，无 Gradle）
│  ├─ AndroidManifest.xml
│  ├─ build.ps1             一键构建脚本（aapt2/javac/d8/zipalign/apksigner）
│  ├─ assets/
│  │  ├─ epic_engine.js     领取状态机脚本（注入 WebView，每 ~0.7s 被调一次 __epicTick）
│  │  ├─ extras_probe.js    安卓手游 + 其他限免探测脚本（商店页内同源 fetch）
│  │  └─ free_history.json  历史限免数据（2018-2026，电脑 737 + 手游 99 = 836 条）
│  ├─ java/com/epicfree/app/
│  │  ├─ ClaimEngine.java   领取引擎：驱动 WebView、自动点验证框、手游直达结算
│  │  ├─ ClaimService.java  后台前台服务（定时任务用，悬浮窗挂 WebView）
│  │  ├─ ClaimActivity.java 可见领取页
│  │  ├─ ExtrasProbe.java   隐藏 WebView 探测手游 / 礼包
│  │  ├─ HistoryActivity.java / History.java  历史限免页与匹配逻辑
│  │  ├─ MainActivity.java  主页、切换账号、合并电脑/手游/礼包列表
│  │  ├─ EpicApi.java       Epic 免费游戏公开接口解析
│  │  ├─ ImageLoader.java   封面加载（LruCache + 磁盘缓存）
│  │  ├─ Notifier.java      通知渠道与通知构建
│  │  ├─ Scheduler / AlarmReceiver / BootReceiver  定时
│  │  ├─ App.java           崩溃兜底（未捕获异常写 crash.log）
│  │  ├─ Results.java / ResultActivity.java  领取结果整理与结果详情页
│  │  ├─ LibrarySync.java   领完同步 Epic 订单库，标记「已入库」
│  │  ├─ CookieStore.java   多账号 Cookie 快照（切换账号互不顶掉）
│  │  ├─ Prefs.java         多账号 / 领取记录按账号隔离 / 日志 / 缓存
│  │  ├─ Game.java          免费条目的数据模型与合并逻辑
│  │  └─ Web.java / StoreWebActivity.java   WebView 配置与登录页
│  └─ res/                  布局、颜色（values 浅色 / values-night 深色）、图标（矢量自适应图标）
├─ tools/                   历史数据生成脚本与封面缓存
├─ docs/                    使用说明与图标预览
├─ LICENSE                  MIT
└─ README.md
```

## 原理与边界（请知悉）

- **不是破解、不是外挂**：App 内嵌桌面 Chrome UA 的 WebView，打开 Epic 官方商店页面，用脚本模拟人「点获取 → 在结算框点添加到库」，全程走 Epic 官方网页和你的真实登录状态。
- **不碰密码、不上传数据**：账号密码只在 Epic 官方登录页输入；App 没有自建服务器、没有统计上报；登录 Cookie 只在 App 私有存储，随时可在主页「清除登录」。
- **只对 0 元订单**：脚本核对结算按钮文案和金额，出现付费按钮或金额非 0 立刻停止并标「未完成」。
- **能自动过人机验证到哪一步**：复选框（hCaptcha / Turnstile）可以自动用真实触摸去点；九宫格选图之类的图片挑战必须手动点一下（不接第三方打码平台）。
- **历史限免数据**：`free_history.json` 来自公开整理的 Epic 历年免费游戏清单（framesgames.com，电脑版 + 手游表），个别缺失日期按 Epic 当期接口与小盒日期核对补齐；历史老游戏封面使用 Steam 商店公开搜索匹配到的 `header.jpg`，匹配不到的条目留空（836 条中 764 条带封面）。Epic 商店 GraphQL 对脚本请求返回 403，所以封面改用 Steam。
- **安卓手游与其他限免**：Epic 的移动端 discover 接口和商店 `storefrontDiscover` GraphQL 对普通 HTTP 客户端返回 403，App 用隐藏的 1dp×1dp WebView 加载 `store.epicgames.com`，在页面内同源 fetch 探测。手游领取走 `store.epicgames.com/purchase?offers=1-<sandboxId>-<offerId>` 直达结算；其他限免仍走商品页。部分礼包不开放国区（接口里的 `countriesBlacklist` 含 CN），会在列表标注并尝试后快速跳过，是否可领以 Epic 结算为准。这些不是 Epic 官方公开 API，Epic 改版后可能需要更新脚本。
- **「同步我的 Epic 库」**：在已登录的隐藏 WebView 里打开 `accounts.epicgames.com/account/transactions/purchases`，再在页面内同源请求 Epic 账号页的订单历史接口 `/account/v2/payment/ajaxGetOrderHistory`，只取每单的 `items[].description` 存到本地 SharedPreferences（按账号隔离）。这不是 Epic 官方公开 API，Epic 改版或触发安全验证（返回 HTML / 401 / 403）时会同步失败并提示原因，不影响其它功能。名字匹配采用「去标点、转小写、整词包含」，个别译名/副标题差异较大的条目可能匹配不上，以 Epic 商城/客户端的游戏库为准。
- **多账号**：Epic 登录 Cookie 同一时间只能保存一个账号；「切换账号」会清除 App 内 Cookie 后打开登录页重新登录，账号列表与各自领取记录保留在本地。如果登录后的昵称与所选账号明显不同，会自动按昵称新建 / 归到对应账号，避免串号。
- **可能失效**：Epic 商店页面结构改版、接口变动、风控升级都可能导致领取失败，日志会给出原因，可改用「去商店手动」。
- **请仅用于自己的 Epic 账号**，不要拿来做批量/商业用途。

## 更新记录

- **v1.5**（2026-12-26）：交互大改 + 稳定性加固，与 v1.4 相比：
  - 新增：主页「刷新」按钮（忽略缓存重拉）；行内「领取 / 不领取」胶囊互点；「不领取」跳过名单；长按批量选择 + 底部批量栏（全选 / 取消 / 恢复领取 / 设为不领取）；领取页「手动接管」「刷新页面」；中止领取确认并把已领记进「上次运行」；结果详情页（已领取 / 已入库 / 没领取 + 原因，点条目进商城）；领完自动同步 Epic 库标「已入库」；设置「自动点验证框」开关；商城页可拖动悬浮刷新；崩溃日志 `crash.log`。
  - 调整：领取遇到出错或卡住改为停住提示、等你处理，不再默默算失败往下走；卡住先自动重载当前页；一键领取尊重已选 / 不领取 / 已入库；列表头部改「本期免费内容 + 刷新 + 更新于」，分「电脑游戏 / 安卓手游 / 限时喜加一」三节；通知可展开且点开直达结果页；历史页数据整理挪到后台线程（打开不再白屏卡顿）；历史标题归一化匹配，减少「库里有却算成没接住」；多账号切换保存 / 恢复 Cookie 快照；后台隐藏 WebView 屏蔽图片视频等重资源。
  - 修复：领取页 / 历史页 / 商城页退出彻底回收 WebView；中止后记录全丢；已入库误显示「未完成」；未登录误判「都已领取过」；列表刷新闪烁与滚动位置跳；进度通知狂刷；打开主页就初始化探测 WebView。
- **v1.4**（2026-12-25，同名版本持续更新包）：新增安卓手游喜加一、其他限免礼包、多账号切换、历史限免与 Epic 订单同步；后续补充领取结果详情、未领取原因、手动领取、游戏封面与商城跳转、卡住自动刷新 / 手动刷新、历史条目商城跳转等体验修复。
- **v1.3**（2026-12-25）：新增「历史限免」页（2018 年至今 737 条记录、封面、按月份分组）；新增「同步我的 Epic 库」「没接住 / 已入库」判断与年度统计、筛选；领取记录不再 30 天过期。
- **v1.2**（2026-12-25）：界面与桌面图标自动跟随系统浅色 / 深色模式；新增 Android 13+ 单色主题图标。
- **v1.1**（2026-12-25）：补齐通知（手动领取也通知、新免费游戏提醒、测试通知）；游戏封面图；自动识别并点击 hCaptcha / Cloudflare 复选框（含悬浮窗后台方案）。
- **v1.0**（2026-12-24）：首个版本，一键领取 + 定时自动领取 + 通知 + 日志。

## License

[MIT](LICENSE)

## 免责与实现说明

EpicFree 是免费开源的 Android 工具（MIT 协议），仅用于方便领取 Epic 官方提供的限免内容。

本工具通过 Android WebView 加载 Epic 官方页面，并在用户自己的设备上辅助完成页面操作；不使用逆向、破解或绕过安全校验的手段。程序仅尝试自动点击简单的复选框类人机验证，不接入打码平台，也不破解 Cloudflare、hCaptcha 等安全验证；遇到图片选择、滑块或其他复杂验证时，需要用户手动接管完成。

本工具不提供游戏付费内容破解，不代持账号，不设置第三方中转服务器；账号信息、登录状态和领取记录均保存在本机。使用本工具时请遵守 Epic Games 的用户协议与相关规则，因平台规则变化、账号风控或使用方式产生的风险由使用者自行承担。
