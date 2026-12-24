# Epic 喜加一（EpicFree）

Android 小工具：自动领取 Epic Games Store 每周的免费游戏（「喜加一」）。纯 Java + 原生 WebView 实现，**不依赖 Gradle、不依赖任何第三方库、没有自建服务器**，安装包只有 100 多 KB。

<p align="center">
  <img src="docs/icon-preview.png" alt="图标预览：浅色 / 深色 / Android 13+ 主题图标" width="720">
</p>

## 功能

- **一键领取 / 定时自动领取**：内嵌桌面版 WebView 打开免费游戏商店页，自动走「获取 → 添加到库 → 订单确认」流程；每天 00:07 / 12:07 后台定时检查，周五上新即领、中午补漏。脚本只对 0 元订单动手，看到付费按钮或非 0 金额会立刻停手。
- **通知提醒**：领到 / 未完成 / 需要人工验证 / 发现新一期免费游戏（同一款只提醒一次，自动领取不开也会检查上新）、一键发送测试通知。
- **游戏封面**：主页、领取页、历史页的列表都带封面缩略图（内存 + 磁盘缓存）。
- **自动过人机验证**：识别 hCaptcha「我是人类」复选框 / Cloudflare Turnstile 复选框，并用真实触摸事件（`MotionEvent` 注入 WebView）自动去点（最多 3 次，每次间隔 ≥5 秒）；图片点选类挑战会在页面里提示由你手动完成，完成前不点任何结算按钮。后台运行时通过几乎全透明的悬浮窗让页面正常排版。
- **历史限免 & 我错过了哪些**：内置 2018 年至今 700+ 条 Epic 限免记录（按月份分组、带封面和日期）；点「同步我的 Epic 库」读取你自己的 Epic 订单历史，把历史清单标成绿色「已入库」/ 红色「没接住」，顶部按年统计「今年送了 N 款、已入库 A 款、没接住 B 款」，支持 全部 / 没接住 / 已入库 筛选。
- **浅色 / 深色自动适配**：界面配色、状态栏图标、桌面图标（深蓝底白蝴蝶结 ↔ 浅蓝底蓝蝴蝶结）全部跟随系统深色模式切换；另带 Android 13+ 单色主题图标。

## 下载

- 安装包在 **[Releases](../../releases/latest)** 页面：下载 `EpicFree-v1.3.apk` 安装即可（Android 8.0+）。
- 当前版本：**v1.3**（versionCode 4），约 106 KB。
- APK SHA-256：`ca176381f7efc367b6145ab41afdffafefa4c0aba7b301208376381d13870771`
- APK 签名证书 SHA-256：`766b2f297f6adca9e2af5712f0ea1833f76bedf9956c3bd0f25a067cb7684885`（后续版本同证书覆盖升级）

### 国内直连下载（GitHub 打不开时）

以下链接与 Releases 里的安装包完全相同（SHA-256 见上），下载后校验再安装：

- jsDelivr CDN（推荐，国内可直连）：
  - https://testingcf.jsdelivr.net/gh/siajdfvty/EpicFree@assets/EpicFree-v1.3.apk
  - https://gcore.jsdelivr.net/gh/siajdfvty/EpicFree@assets/EpicFree-v1.3.apk
- 第三方 GitHub 加速代理（公益服务，不保证长期稳定，失效就换下一个）：
  - https://gh-proxy.com/https://github.com/siajdfvty/EpicFree/releases/download/v1.3/EpicFree-v1.3.apk
  - https://gh-proxy.org/https://github.com/siajdfvty/EpicFree/releases/download/v1.3/EpicFree-v1.3.apk
  - https://ghproxy.imciel.com/https://github.com/siajdfvty/EpicFree/releases/download/v1.3/EpicFree-v1.3.apk
  - https://xsadwsd.kdns.fr/https://github.com/siajdfvty/EpicFree/releases/download/v1.3/EpicFree-v1.3.apk
  - https://fastgit.cc/https://github.com/siajdfvty/EpicFree/releases/download/v1.3/EpicFree-v1.3.apk

> 系统可能提示「未备案 / 有风险」，这是自签名个人作品的正常提示，选「继续安装」即可；所有源码都在本仓库，可自行审阅或重新构建。

## 使用说明

完整图文步骤见 **[docs/使用说明.md](docs/使用说明.md)**，包含：首次登录与权限配置（通知 / 电池优化 / 悬浮窗 / OriginOS 后台放行）、日常领取、人机验证行为、通知一览、历史限免与同步原理、失效场景等。

简要三步：

1. 打开 App → 「登录 Epic / 打开商店」登录自己的 Epic 账号（Cookie 只保存在手机 App 私有存储里）。
2. 主页打开「自动领取」开关，按提示允许通知、忽略电池优化；需要后台自动勾选验证框再开「悬浮窗权限」。
3. 想随时领就点「一键领取本期免费游戏」；想看历史就点「历史限免 · 看看我错过了哪些 →」，再点「同步我的 Epic 库」。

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

历史清单打包在 `android\assets\free_history.json`（紧凑数组 `[标题, 开始毫秒, 结束毫秒, 封面URL]`）。

```powershell
pwsh -NoProfile -File .\tools\build_history.ps1
```

脚本会重新抓公开整理的 Epic 历年免费游戏档案（framesgames.com），并用 `tools\history_cache.json` 里缓存的 Steam appid 补齐封面；没命中的标题会再查一次 Steam 商店搜索接口。

## 目录结构

```
├─ android/                 安卓工程（纯 Java，无 Gradle）
│  ├─ AndroidManifest.xml
│  ├─ build.ps1             一键构建脚本（aapt2/javac/d8/zipalign/apksigner）
│  ├─ assets/
│  │  ├─ epic_engine.js     领取状态机脚本（注入 WebView，每 ~0.7s 被调一次 __epicTick）
│  │  └─ free_history.json  历史限免数据（2018-2026，700+ 条）
│  ├─ java/com/epicfree/app/
│  │  ├─ ClaimEngine.java   领取引擎：驱动 WebView、自动点验证框
│  │  ├─ ClaimService.java  后台前台服务（定时任务用，悬浮窗挂 WebView）
│  │  ├─ ClaimActivity.java 可见领取页
│  │  ├─ HistoryActivity.java / History.java  历史限免页与匹配逻辑
│  │  ├─ MainActivity.java  主页
│  │  ├─ EpicApi.java       Epic 免费游戏公开接口解析
│  │  ├─ ImageLoader.java   封面加载（LruCache + 磁盘缓存）
│  │  ├─ Notifier.java      通知渠道与通知构建
│  │  ├─ Scheduler / AlarmReceiver / BootReceiver  定时
│  │  ├─ Prefs.java / Game.java / Web.java / StoreWebActivity.java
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
- **历史限免数据**：`free_history.json` 来自公开整理的 Epic 历年免费游戏清单（framesgames.com），个别缺失日期按 Epic 当期接口与小盒日期核对补齐；历史老游戏封面使用 Steam 商店公开搜索匹配到的 `header.jpg`，匹配不到的条目留空。Epic 商店 GraphQL 对脚本请求返回 403，所以封面改用 Steam。
- **「同步我的 Epic 库」**：在已登录的隐藏 WebView 里打开 `accounts.epicgames.com/account/transactions/purchases`，再在页面内同源请求 Epic 账号页的订单历史接口 `/account/v2/payment/ajaxGetOrderHistory`，只取每单的 `items[].description` 存到本地 SharedPreferences。这不是 Epic 官方公开 API，Epic 改版或触发安全验证（返回 HTML / 401 / 403）时会同步失败并提示原因，不影响其它功能。名字匹配采用「去标点、转小写、整词包含」，个别译名/副标题差异较大的条目可能匹配不上，以 Epic 商城/客户端的游戏库为准。
- **可能失效**：Epic 商店页面结构改版、接口变动、风控升级都可能导致领取失败，日志会给出原因，可改用「去商店手动」。
- **请仅用于自己的 Epic 账号**，不要拿来做批量/商业用途。

## 更新记录

- **v1.3**（2026-12-25）：新增「历史限免」页（2018 年至今 737 条记录、封面、按月份分组）；新增「同步我的 Epic 库」「没接住 / 已入库」判断与年度统计、筛选；领取记录不再 30 天过期。
- **v1.2**（2026-12-25）：界面与桌面图标自动跟随系统浅色 / 深色模式；新增 Android 13+ 单色主题图标。
- **v1.1**（2026-12-25）：补齐通知（手动领取也通知、新免费游戏提醒、测试通知）；游戏封面图；自动识别并点击 hCaptcha / Cloudflare 复选框（含悬浮窗后台方案）。
- **v1.0**（2026-12-24）：首个版本，一键领取 + 定时自动领取 + 通知 + 日志。

## License

[MIT](LICENSE)