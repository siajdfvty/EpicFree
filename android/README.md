# Epic喜加一 v1.6.1（工程说明）

无 Gradle、纯 Java + WebView 的安卓工具：聚合 Epic 免费内容，并在应用内自动领取。

## 目录结构

| 路径 | 职责 |
| --- | --- |
| `java/com/epicfree/app/Game.java` | 免费条目数据模型、合并 / 过滤规则 |
| `History.java` | 历史限免（内置数据 + 本机自动归档）与「是否领过」匹配 |
| `Results.java` | 单次运行结果快照生成与保存 |
| `Prefs.java` | SharedPreferences 封装（基础开关 / 缓存 / 日志；账号与领取数据转发到下面两个类） |
| `AccountStore.java` | 账号与登录会话存储：多账号列表、当前/待切换账号、Cookie 快照、账号级数据清理 |
| `ClaimPrefs.java` | 账号级领取数据：已领取记录、不领取选择、上次运行/结果、通知去重、已同步的 Epic 库标题 |
| `EpicApi.java` | 官方接口抓取与解析（电脑 / 手游 / 礼包·DLC） |
| `ClaimEngine.java` + `assets/epic_engine.js` | 页面自动领取状态机（Java 侧步进，JS 侧探测） |
| `Protocol.java` / `ClaimScripts.java` / `ClaimTexts.java` | Java↔JS 事件协议常量、注入脚本、提示文本与汇总 |
| `ClaimUi.java` | 领取页条目行与状态标签绘制 |
| `RunState.java` | 进程内共享的运行状态集中管理（替代散落的静态字段） |
| `BackCompat.java` | 返回键兼容（Android 13+ 用 OnBackInvokedDispatcher） |
| `ExtrasProbe.java` + `assets/extras_probe.js` | 隐藏 WebView 探测礼包 / DLC / 上游限免 |
| `LibrarySync.java` | 隐藏 WebView 读取 Epic 订单记录，校准入库状态 |
| `ClaimService.java` | 后台自动领取前台服务 |
| `Scheduler.java` / `AlarmReceiver.java` / `BootReceiver.java` / `TimeChangeReceiver.java` | 定时检查与中断续跑 |
| `MainActivity.java` / `ClaimActivity.java` / `HistoryActivity.java` / `ResultActivity.java` / `StoreWebActivity.java` | 界面层 |
| `HomeGameList.java` | 主页免费列表渲染与单行「领取 / 不领取」切换 |
| `HomeStatusView.java` | 主页状态区（账号 / 下次检查 / 电池优化 / 自启动 / 上次运行 / 日志）渲染 |
| `AccountDialogs.java` | 账号切换 / 清除相关对话框 |
| `CookieStore.java` | Cookie 快照与恢复 |
| `Web.java` | WebView 统一配置与拦截策略 |
| `Notifier.java` | 通知渠道与通知构建 |
| `Util.java` | 公共小工具：JS 字符串解码、assets 读取、dp 换算、异常日志 |
| `tests/` + `run-tests.ps1` | 纯 Java 逻辑回归测试（普通 JVM 运行，不需要模拟器） |

## 历史限免本地自动归档

历史页的数据来自三部分合并：`assets/free_history.json` 内置历史 + 本机自动归档 + 当前缓存的免费列表。

- 每次刷新 / 合并免费列表（`Prefs.mergeAndSaveGames`：打开主页、定时检查、后台自动领取、历史页刷新都经过这里）时，把已开始的 PC 周免、安卓手游写入 App 私有存储（`epicfree` SharedPreferences 的 `historyArchive` 键，全局一份，不随账号清空删除）。
- 不归档未开始的档期、其他限免礼包（`extra`）和发行商限免（`deal`），和主页当期列表保持一致。
- 去重按「类别 + 归一化标题同名规则 + 开始时间相差 ≤ 4 天」判断；合并时与内置历史同一条只补空字段，不重复、不覆盖原档期。
- 换期后新游戏仍留在历史页；局限是卸载 App / 清除数据会丢本机归档，整周完全没联网刷新会漏。

## Java ↔ JS 协议

`epic_engine.js` 的 `res(type, data)` 会写入状态对象，`ClaimEngine` 轮询读取：

- `e = idle / needlogin / hold / done / bought / failed`：整体状态
- `e = user` + `k = captcha / gate / ...`：需要人工处理
- `e = mobile` + `note`：`clickedGet` / `clickedOrder` / `post` / `paidlabel:<金额>` 等阶段事件
- `note` 字符串前缀约定：`btn:`、`paidlabel:`、`post`

修改任一侧的事件名或 `note` 约定时，需同步修改另一侧（常量集中在 `Protocol.java`）。

## 构建

要求：JDK 17、Android SDK（build-tools 34.0.0、platforms/android-34）。

```powershell
pwsh -File build.ps1 -Sdk "C:\path\to\android-sdk" -Jdk "C:\path\to\jdk-17" -OutDir <输出目录>
```

- 默认签名密钥：`android\keystore\epicfree.jks`（已在 `.gitignore` 中忽略，工程目录之外不要分发签名密钥）。首次运行若不存在会自动生成一张演示证书；想用自己证书覆盖升级，按 `build.ps1` 顶部的 `$ksPass` / `$ksAlias` 约定放进该位置即可。
- 版本号：`versionCode 23` / `versionName 1.6.1`。

## 测试

```powershell
pwsh -File run-tests.ps1 -Sdk "C:\path\to\android-sdk" -Jdk "C:\path\to\jdk-17"
```

纯 Java 测试（不需要模拟器，共 169 项），覆盖：
- 标题归一化 / 版本后缀匹配（含 `Collector's Edition` 撇号归一化）、条目前缀与地区限制判断、`parseTime`、协议常量与汇总文案；
- 未来档期过滤：手游 / 发行商限免 / 礼包未开始不算当前可领，`parseMobileOffers` / `parseSalesBridge` 跳过只有未来窗口的条目；
- `AccountStore`：旧单账号数据迁移、登录绑定与昵称复用、`pendingAccount`、退出登录；占位账号（`账号 N`）只在没有本机记录/登录快照时允许被真实昵称认领，避免两个账号记录混用；
- `ClaimPrefs`：多账号领取记录 / 不领取 / 结果 / 通知去重 / 上次运行互相隔离，单账号删除与清空全部账号；
- 历史限免本地自动归档：只记已开始的 PC / 手游、字段保留、同标题同档期去重、同标题换期算新条目、同标题不同类别分开、刷新合并联动换期保留旧条目、与内置历史三路合并不重复且不覆盖原档期、清空账号不影响归档；
- 账号与领取记录的存储读写细节（用内存 `FakePrefs` 替代 Android SharedPreferences）。

`tests/lib/json-20240303.jar` 是测试运行在普通 JVM 上时使用的 `org.json` 实现（Android SDK 的 `android.jar` 里 `org.json` 是桩代码，不能直接运行）。

## 文案

布局、通知渠道/通知标题、账号切换与清除对话框的文案已放在 `res/values/strings.xml`；运行日志与领取结果原因文本仍保留为代码内中文（属于业务记录数据）。