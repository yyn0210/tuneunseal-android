# TuneUnseal Android M5 设计规格（在线搜索、5 插件联调、播放缓存与下载）

> 适用范围：M5（PRODUCT-195），对齐桌面公开基线 v0.6.1 的在线搜索与下载功能（对齐方案 OS-01..OS-09，
> §2.6/§3/§5.7/§6.3）。本里程碑交付音源发现与设置持久化、搜索校验/代际隔离/两阶段并发、结果筛选与
> 隐藏、播放缓存（`plugin_data` 透传、NetGuard 直连 HTTP）、下载目录（MediaStore/SAF/API 28 回落）、
> 单曲与批量下载（前台服务 `dataSync` 通知、3 并发、去重、`.part`、校验、唯一命名、封面内嵌与
> `cover_warning`）、在线页与设置页集成、双语/明暗/无障碍/响应式，以及单测与文档。自动更新（M6）、
> 法律与真机验收（M7）不在本文范围内。
>
> 实现状态：实现与本地验证证据已具备；M5 里程碑（PRODUCT-194）尚未验收，需审查与独立验证；OS-09
> 真实 5 插件联调需在私有环境独立验证（见 §10）。
>
> 已确认默认决策：下载使用前台服务 `dataSync` + 常驻通知；API 29+ 默认保存到 `MediaStore.Downloads`
> 下的 `Download/TuneUnseal`（无需存储权限），API 28 回落应用私有 `filesDir/downloads`；自定义目录用
> SAF `ACTION_OPEN_DOCUMENT_TREE` 并持久化读写授权；播放采用“先缓存后播放”（OS-06 取舍）；封面嵌入失败
> 不阻塞下载，提示“已下载，但封面嵌入失败”；沿用插件宿主明文 HTTP 策略（不新增 `usesCleartextTraffic`）。
> 公开仓库/文档/测试/CI 仅使用合成来源 ID（`com.example.*`）、MockWebServer 与合成音频字节，不包含任何
> `.tupkg`、真实插件 ID/主机白名单/哈希/私有仓库信息或密钥；真实 5 个音源 `.tupkg` 只在私有环境本地联调。

## 1. 模块与代码布局

| 模块 | 内容 |
| --- | --- |
| `core:online` | `OnlineModels.kt`（`OnlineTrack`、`OnlineSourceError`、`HiddenReason`、`OnlineConfig`/`OnlineTimeouts`、事件/结果模型）；`OnlineContract.kt`（`tuneunseal.online.v1` 契约：搜索参数 `{"query","limit"}`、响应解析与校验、`resolve` 参数/响应 `plugin_data` 原样透传、URL 校验、`stage_b_size_ok`、试听识别、大小/格式/筛选纯函数）；`OnlineSources.kt`（OS-01 音源发现/确定性排序、OS-02 插件可用性分类、`PluginManagerOnlineGateway`、下载目录提示/结果面板状态/校验消息等纯函数）；`OnlineService.kt`（OS-03/04 两阶段并发搜索、OS-06 `acquireOnlineAudio` 缓存与 resolve 回退、OS-08 `downloadOnlineTrack` 校验/临时文件/封面/发布）；`OnlineDownloads.kt`（文件名清洗/限制/保留名、扩展名推断、`fnv1a64Hex`、`DownloadDirectory`、`FileDownloadDirectory` 硬链接/独占创建不覆盖发布）；`OnlineCover.kt`（封面抓取校验：URL/大小/Content-Type/魔数，失败仅警告）；`OnlineNetGuard.kt` + `GuardedHttpClient.kt`（OkHttp 4.12.0 直连，手动重定向≤5 跳，每跳 NetGuard 私网/回环/链路本地/CGNAT/ULA/TEST-NET 等阻断与 DNS 固定，连接/总时限，响应上限） |
| `core:library` | `CoverEmbedder.kt` + `TagWriter.applyCover/verifyCover`（MP3/FLAC/WAV/MP4/OGG 封面写入：同目录临时副本 → 写入 → 读回校验 → 替换；任何失败清理临时文件且不破坏原始字节；容器不支持抛 `CoverEmbedException`） |
| `core:model` | `Settings.kt`：`online_sources`/`online_sources_set`/`online_limit`（5–50 钳位、去重、未设置默认全选、主动全不选持久化、未知 ID 保留、`onlineSelectedSourcesFor` 只取当前可用顺序）、`download_dir`（SAF tree URI 或桌面绝对路径合法，空为默认；`isSafTreeUri` 严格校验 scheme/authority/tree id/无 query/fragment/穿越/空白）、`withDownloadDir`/`withOnlineLimit`/`withOnlineSelectedSources`/`toggledOnlineSource` |
| `feature:online` | `OnlineUiState.kt`（纯展示模型/格式化/筛选可见集/隐藏计数/选择切换与裁剪/限制钳位/来源名与错误格式/未确认辅助函数）；`OnlineScreen.kt`（在线页：搜索栏、校验/状态横幅、下载目录提示、无插件/停用插件空态 + “前往插件管理”、来源 `FilterChip` + 全选/全不选 + 每源条数滑块 5–50、筛选/隐藏摘要/显示不可播放开关、单源/全部失败错误横幅（“全部音源搜索失败”）、搜索/探测进度、全选 + 批量下载 + 进度、≥840dp 宽表 / 窄卡片、行内勾选/播放/下载与下载状态/封面警告、空/全隐藏/筛选无结果态、无障碍语义）；`OnlineSettingsSection.kt`（设置页“在线搜索”与“下载目录”两节：来源选择、限制滑块、当前生效目录、默认/自定义状态、选择目录/恢复默认、保留说明） |
| `app` | `online/DownloadDirPlanning.kt`（`planDownloadDir` 纯逻辑：SAF/默认 MediaStore/API 28 应用私有回落/非法自定义值回落并标记；`decodeSafTreeDisplay`；`audioMimeForExt`；`UniqueDownloadNameAllocator` 保留名 + 现有名分配 ` (n)`）；`online/AndroidDownloadDirectories.kt`（`MediaStoreDownloadDirectory`：`IS_PENDING` 插入、唯一命名、读取实际 `DISPLAY_NAME`、失败重试与删除；`SafTreeDownloadDirectory`：持久化授权校验、`DocumentFile` 创建/写入/失败删除；`resolveDownloadDirectory`；缓存目录 `.part` 临时文件 `.tuneunseal-<token>.part`）；`online/OnlineDownloadQueue.kt`（批量每批独立 `Semaphore(3)`、单曲信号量、进行中去重、行状态/批次计数/最近完成、失败不中断、`clearFinishedRows`、完成回调、scope 取消时清理残留进行中状态与 `activeBatches`）；`online/OnlineDownloadNotifications.kt`（通知快照/进度纯函数）；`online/OnlineDownloadServiceLifecycle.kt`（纯生命周期策略：记录最新 `startId`、重叠入队后按最新 `startId` 停止、观察器单次启动、不活跃启动跳过前台、完成通知按序号去重）；`online/OnlineDownloadService.kt`（`dataSync` 前台服务：常驻进度通知、完成通知、通知权限拒绝时降级、启动失败不崩溃、队列不活跃按最新 `startId` 停止）；`online/OnlineCoordinator.kt`（进程级 `OnlineHost`：插件音源刷新、设置流、搜索代际+取消、播放缓存→`PlaybackController.playQueue`、单曲/批量入队并启动前台服务、队列状态映射到 UI 状态、完成提示）；`ui/AppViewModel.kt`（在线状态流与动作）；`ui/TuneUnsealApp.kt`（第 5 个底部入口 `Online` 路由 `online`、在线页、设置页在线/下载槽位、SAF 目录选择与持久授权、插件变更/恢复前台刷新、播放前通知权限申请）；`feature:settings`（`onlineSettingsSlot` 扩展点）；`feature:plugins`（`onPluginsChanged` 回调：安装/卸载/启停后触发音源刷新） |
| 依赖/清单 | 新增 `android.permission.FOREGROUND_SERVICE_DATA_SYNC` 与 `.online.OnlineDownloadService`（`exported=false`、`foregroundServiceType="dataSync"`）；复用 `POST_NOTIFICATIONS`/`FOREGROUND_SERVICE`/`FOREGROUND_SERVICE_MEDIA_PLAYBACK`/`WAKE_LOCK`/`INTERNET`，不新增存储/媒体/位置/录音权限，`allowBackup="false"` 保持；新增运行时依赖 `androidx.documentfile 1.0.0`（M4 目录已有）；不引入 WebView/FFmpeg |

## 2. 音源发现与设置（OS-01 / OS-02）

- **OS-01 音源发现**（`discoverOnlineSources`）：读取 `PluginManager.scan()` 中 `valid && enabled` 且清单
  `capabilities` 含 `online-search` 的插件；显示名=`manifest.name`，`source_id`=`manifest.id`；按
  `id` 再 `name` 字典序确定性排序。停用/无效/卸载的插件立即从可用音源消失。
- **可用性分类**（`classifyOnlineAvailability`）：至少一个有效且启用的在线搜索插件 → `READY`；没有任何
  有效/无效在线搜索插件 → `NOT_INSTALLED`（提示安装并跳转插件管理）；其余（存在但全部停用/无效）→
  `DISABLED_OR_INVALID`（提示前往插件管理启用）。无效目录的原始 `plugin.json` 文本做尽力检测
  `manifestTextMayBeOnlineSearch`（永不抛异常），用于仍显示“插件未启用/无效”而不是“未安装”。
- **OS-02 设置持久化**（复用 `settings.json` 同键）：
  - `online_sources`：默认 `[]`；`online_sources_set=false`（从未配置）时视为**全选**所有当前可用音源，
    加载时清空存储列表；一旦用户切换过任一来源或全选/全不选，`online_sources_set=true` 并保存选择，
    **主动全部取消**（`online_sources=[]`、`online_sources_set=true`）持久化为“一个都不选”（有效选择为空，
    搜索被“至少勾选一个音源”拦截，不会回退全选）。
  - 加载/保存清洗：trim、去空、去重保序；未知/已卸载 ID 保留在持久化列表（重装后恢复选择），但
    `onlineSelectedSourcesFor(availableStores)` 只返回当前可用音源且按可用顺序排列。
  - `online_limit`：整数，默认 20，`clampOnlineLimit` 钳位到 5–50；UI 滑块 5–50（`steps=44`），主页/设置页
    一致。
  - `toggledOnlineSource(sourceId, selected, available)`：仅接受当前可用 ID；结果按可用顺序重写选择集；
    `selectAll` 记录全部可用 ID 或空集并置 `online_sources_set=true`。
  - 来源变更（插件安装/卸载/启停、返回前台、进入在线/设置页）调用 `refreshOnlineSources` 重新发现并
    重新应用设置；`OnlineSettingsSection` 与在线页来源区共享同一状态流。

## 3. 搜索校验、代际隔离与两阶段并发（OS-03 / OS-04）

### 3.1 校验与代际（OS-03）

- 依次校验并给出可读中文提示（`validationMessage` 横幅，优先级与桌面一致）：
  1. 空关键词（trim 后）→ `online_validation_empty_query`（“请输入关键词”）；
  2. `NOT_INSTALLED` → 提示未安装在线搜索插件并前往“插件管理”；
  3. `DISABLED_OR_INVALID` → 提示在线搜索插件未启用/无效，前往“插件管理”启用；
  4. 有效选中音源数为 0 → `online_validation_no_sources`（“至少勾选一个音源”）。
- 搜索进行中（`searching=true`）忽略重复触发（`canStartSearch`/`search()` 早退）。
- 每次合法搜索 `SearchGenerationTracker.begin()` 递增代际；旧搜索协程被取消，所有事件/回调仅在
  `isCurrent(gen)` 时写入状态，旧完成事件/迟到增量不会覆盖新结果；新搜索同时使旧播放获取失效
  （`playGeneration` 递增并取消播放任务）。
- 新搜索代际重置（桌面 `start_online_search` 对齐）：`searching=true`、`hasSearched=true`、`probing=false`、
  完成/失败源集合清空、`tracks`/`sourceErrors`/`selectedKeys` 清空、`statusMessage`/`validationMessage`
  清空、旧播放加载状态清空；**保留** `filterText` 与 `showHidden`；已完成的下载行状态重置
  （`queue.clearFinishedRows()`），运行中/排队中的下载行保留并继续在后台写入。

### 3.2 两阶段并发（OS-04，`OnlineService.search`）

- 参数：阶段 A 每源并发调用插件 `search`，参数 `{"query": <trim 后查询>, "limit": 5..50}`，单次超时
  `searchMs=20s`；返回行做契约解析与校验，按请求来源顺序收集；某源失败隔离为
  `OnlineSearchEvent.SourceFinished(sourceId, rows=[], error=<中文可读错误>)`，其它源不受影响，错误按
  请求来源顺序展示“来源名：错误”；全部失败且无结果时显示“全部音源搜索失败”。每源完成立即发出
  `SourceFinished` 增量预览。
- 阶段 B 探测（仅搜索完成后对未强制隐藏且缺格式/大小（`!hasSize()`：格式空白或大小 ≤0，`forcedHidden`
  为插件显式标记不可播/隐藏的行）的行探测，不要求已有 `stream_url`；`resolve` 用于补全直链/格式/大小/
  封面）：最多 12 个并发探针（轮转分片分配行，`Semaphore(12)` 语义的 `coroutineScope` 工人），共享总
  预算 `probeBudgetMs=15s`；单次 `resolve` 超时 `min(probeMs=6s, 剩余预算)`，预算耗尽后不再发起后续
  探测，保留阶段性行；单行 `resolve` 无效/失败/超时忽略并保留原行（`resolve` 返回大小不合理时丢弃该次
  探测结果，保留原有合法 `stream_url`）；解析到的格式/大小/封面/`plugin_data` 回填到结果。最后发出
  `Done(result)`。
- 客户端在全部选中源均结束阶段 A 且搜索仍进行时显示 `probing=true`（“正在补全音频信息…”）。
- 播放/下载时 `resolve` 单次超时 `resolveMs=15s`，插件调用/解析失败可回退已有合法 `stream_url`
  （OS-06）；但 `resolve` 成功返回而大小不合理（`stageBSizeOk` 不通过）时直接报错“解析结果大小无效”，
  即使已有合法 `stream_url` 也不回退（当前决策，由 `resolve rejects implausible resolved sizes` 与
  下载无效大小用例锁定）；插件缺失/停用不回退。
- 音频/封面直连 HTTP（`GuardedHttpClient` + `OnlineNetGuard`，生产 `allowPrivateNetwork=false`）：仅由
  宿主下载，插件不直接传输音频字节；拒绝非 http(s)、私网/回环/链路本地/多播/文档网段等目标，DNS 全量
  校验并固定，手动重定向≤5 跳且每跳重新校验，连接 10s、图片/探测 8s、音频下载总 120s，响应体上限
  （音频 100 MiB、封面 10 MiB、探测 1 MiB）。

## 4. 结果筛选与隐藏（OS-05）

- 列（宽表 ≥840dp）：勾选 / 播放 / 歌曲 / 歌手 / 专辑 / 时长 / 格式 / 大小 / 来源 / 下载；窄屏（<840dp）
  卡片展示相同字段；缺失值显示 `—`、`未知歌手`、`未知专辑`；时长 `m:ss`，大小 `formatSizeText`；
  跨源结果不去重。
- 隐藏策略（`visibleOnlineTracks`）：默认隐藏不可播行（无直链/无格式/无大小）与 `trial_clip`
  （时长≥60s 且体积低于阈值：mp3≈5.5 KB/s、flac/wav/ape≈20 KB/s，`OnlineContract.finalizeHiddenReason`）；
  隐藏摘要 `已隐藏 N 首（未找到直链 X / 仅试听 Y）`（`hiddenSummaryText`，UI 用本地化字符串
  `online_hidden_summary` 渲染计数）；“显示不可播放”开关（`showHidden`）显示全部行并带不可播标签
  （“仅试听片段”/“未找到直链”）；全隐藏时给出空态并可直接开启“显示不可播放”。
- 筛选（`visibleOnlineTracks` 内 `filter`）：多关键词空白分词，AND 语义；支持字段前缀 `歌名:`/`歌手:`/
  `专辑:`（中英文冒号均可），大小写不敏感；支持“清除筛选”按钮；无命中显示筛选空态。
- 勾选：仅可播行可勾选；全选/取消全选只作用于当前可见（筛选+显示策略后）可播行；新结果/筛选变化后
  `pruneSelection` 保留仍然存在的选中键，批量下载只取选中且可播的行。

## 5. 播放与缓存（OS-06）

- 点击行内播放（或行点击）调用 `OnlineCoordinator.play(track)`：仅可播行；同一曲目加载中忽略重复；新
  播放请求使旧请求代际失效并取消旧任务。
- 缓存优先：`OnlineService.acquireOnlineAudio(track, cacheDir)` 先按 `fnv1a64Hex(sourceId, track.id)` 在
  `cacheDir/remote/<source_id>/<hash>.<ext>` 查找已存在非 `.part` 文件，命中直接返回（不发插件调用、
  不发网络请求）。
- 未命中：校验插件可用性（停用/卸载/无 `online-search` → 可读错误）→ `resolve` 获取直链与更新后的
  元数据（格式/大小/封面/`plugin_data`；失败回退已有合法 `stream_url`）→ 宿主 `GuardedHttpClient` GET：
  HTTP 2xx、`Content-Length` 预检 ≤100 MiB、流式读取 ≤100 MiB、先写 `<hash>.<ext>.part`、关闭/校验后
  原子重命名为正式缓存文件；网络/读取/大小/取消失败删除 `.part`；文件 <32 KiB 视为提示音/试听片段，
  删除缓存并报“音频过短，可能是提示音或试听片段”。扩展名取直链/Content-Type 已知音频类型。
- 播放：缓存文件以 `QueueItem(id="online:<source_id>:<track.id>", path=<缓存绝对路径>, sourceLabel=<来源显示名>)`
  交给 `PlaybackController.playQueue(listOf(item), 0)`，复用现有 Media3/MediaSession/通知/队列体系；不提供
  “播放全部”/自动连播搜索结果。
- `plugin_data`：搜索响应中的不透明 JSON（对象/数组/字符串/数字/布尔/null）保存在 `OnlineTrack`，
  `resolve` 请求原样回传（`{"source_id","track","plugin_data"}`）；解析后的 `resolve` 响应若更新
  `plugin_data` 则覆盖并传播到后续 resolve/下载；未知/缺失时可选；不解析其内部结构。
- 下载成功不删除缓存文件；清空缓存（M2 设置页）会清理 `cacheDir/remote/`。
- 失败/取消时 UI 状态条显示可读错误（含 `获取音频失败：…`），不改变当前播放。

## 6. 下载目录（OS-07）

- `Settings.download_dir` 语义（Android 取舍）：空字符串=平台默认；自定义=SAF tree URI
  （`content://<authority>/tree/<docId>`，需 `persistableUriPermission` 读写）；桌面绝对路径仍被
  `Settings.sanitized()` 接受以保持 schema 兼容，但在 Android 上不解析为可写目录，`planDownloadDir` 回落
  默认并标记 `customRequestedButIgnored`。
- 生效规则（`planDownloadDir(downloadDir, sdkInt, filesDirPath)`）：
  - 合法 SAF tree URI → `SAF_TREE`（API 28 同样可用），显示路径为解码后的 `primary:Download/X` →
    `Download/X`（`decodeSafTreeDisplay`）；
  - 默认或非法自定义值：API ≥29 → `MEDIA_STORE_DEFAULT`，显示 `Download/TuneUnseal`，实际发布到
    `MediaStore.Downloads`（`VOLUME_EXTERNAL_PRIMARY`，`RELATIVE_PATH=Download/TuneUnseal/`，`IS_PENDING`
    流程，无需存储权限）；API 28 或外部存储不可用 → `APP_PRIVATE_FALLBACK`，`filesDir/downloads`
    （`FileDownloadDirectory`）。
- 设置页（`OnlineSettingsSection` 下载目录节）：显示当前实际生效路径、`默认`/`自定义` 徽标、“选择目录…”
  （`ACTION_OPEN_DOCUMENT_TREE`，`takePersistableUriPermission` 读写授权；失败/未授权提示
  `settings_download_dir_invalid` 并不保存；成功立即保存并提示“下载目录已更新”）、“恢复默认”（仅自定义
  时可用，清空 `download_dir` 并提示“已恢复默认下载目录”）、“清空缓存或本地数据仍保留已下载歌曲”说明。
- 在线页工具行显示当前目录与默认/自定义状态。
- 保存/发布流程（MediaStore / SAF）：下载先写应用缓存暂存 `.part` 文件（`cacheDir/online-download-tmp/
  .tuneunseal-<token>.part`，封面嵌入在暂存文件上完成），发布时在目标目录分配唯一名称（`stem.ext`、
  `stem (1).ext`…，现有名称查询 + 保留名，进程内 `PUBLISH_LOCK` 串行化分配+创建以避免并行重复），
  写入后删除暂存文件；失败删除半成品目标并重试（8 次），最终失败返回可读错误且不覆盖已有文件。
  MediaStore 插入后读取实际 `DISPLAY_NAME`（provider 可能自动重命名）作为返回文件名。SAF 创建后使用
  实际 `DocumentFile.name`。
- 设置页/在线页显示非法持久化自定义值（如权限被撤销/Provider 失效）：运行时回落默认，SAF 目录在
  `ensureReady` 校验授权并返回“下载目录授权已失效，请重新选择下载目录”；选择新目录即可恢复。
- 单测覆盖默认/API 28/自定义 SAF/合法与非法值/SAF 显示解码/扩展名 MIME/唯一命名与保留名。

## 7. 单曲与批量下载（OS-08）

- 入口：行内下载按钮（单曲）；全选 + “下载选中”（批量，只包含选中且可播曲目）。无选中/全部不可播时
  状态条提示 `online_no_downloadable_selected`；全部已在下载中提示 `online_selected_downloading`。
- 队列（`OnlineDownloadQueue`）：
  - 批量每次入队创建独立批次与 `Semaphore(3)`（每批最多 3 并发）；单曲走独立信号量；同一 `source_id:id`
    进行中/批次内重复自动去重（跳过并计数）；批内失败不中断其它曲目；`clearFinishedRows` 在新搜索时清除
    已完成/失败行状态。
  - 行状态 `QUEUED → RUNNING → SUCCESS/FAILED`，带 `fileName`/`message`/`coverWarning`；批次状态
    `total/done/success/failure/coverWarnings/active/firstError/firstCoverWarning`；最近完成记录供通知使用。
  - 背景执行：入队后启动 `OnlineDownloadService`（`startForegroundService`，`dataSync` 类型，通知渠道
    `tuneunseal_downloads`，低重要性、名称/描述分离、无常驻声音/角标）。每次 `onStartCommand` 更新最新
    `startId`；常驻通知显示批量进度（`done/total`）或单曲进行中；队列不活跃后移除前台通知、在允许通知时
    发出完成通知（批量汇总 + 首个错误/封面警告；单曲 `已下载：<文件名>`/失败原因/封面警告组合；同一完成
    序号每个服务实例最多通知一次，权限被拒时不补发），然后用最新 `startId` 调用 `stopSelf`（重叠入队
    后也能真正停止，不残留已启动非前台服务）。`onStartCommand` 时队列已不活跃则跳过 `startForeground`
    直接收尾，避免通知闪现。Android 13+ 未授予 `POST_NOTIFICATIONS` 或前台启动被拒绝时不崩溃（下载继续
    在进程内，完成提示改为页面状态条）；服务启动失败 `runCatching` 后按最新 `startId` 停止。
  - 队列取消（进程级 scope 取消）：批量/单曲的进行中键、行状态与批次计数被清理，残留批次 `active=false`
    且不计入完成（不发完成通知），避免 `activeBatches` 长期保持活跃导致服务/通知不停止。
  - 成功后：行内/状态条显示“已下载：<文件名>”；有封面警告时追加“已下载，但封面嵌入失败：<原因>”
    （`online_cover_warning_message`）。失败：行内与状态条显示可读中文错误（`下载失败：…`），批量继续。
  - 单曲/批量完成后 UI `batch.summaryMessage` 与状态条使用同一格式化（`online_batch_done`/
    `online_batch_done_cover` + 首个封面警告/首错）。
- 下载校验（`OnlineService.downloadOnlineTrack`，顺序）：
  1. 插件可用且曲目可播（不可播/试听直接拒绝）；
  2. `directory.ensureReady()`；
  3. `resolve` 获取直链/更新元数据，失败回退已有合法 `stream_url`；
  4. 宿主 GET：HTTP 2xx；`Content-Length` 预检 ≤100 MiB；拒绝明确非音频 `Content-Type`
     （`text/*`、`image/*`、`application/json`、`xml`、`javascript`）；扩展名按 Content-Type → 最终 URL →
     原 URL → `resolve` 格式优先级推断；
  5. 写入目标临时 `.part`（文件系统目标在目标目录 `.tuneunseal-<随机>.part`；MediaStore/SAF 暂存于缓存
     目录，见 §6）；流式读取 ≤100 MiB；`Content-Length` 与实际字节数不一致拒绝；<32 KiB 拒绝；
  6. 尽力封面：有 `coverUrl` 时抓取（校验见 `OnlineCover`）并调用 `CoverEmbedder.embedCoverInFile`
     （失败/容器不支持仅设置 `coverWarning`，不影响音频发布）；
  7. 发布：唯一不覆盖名称（` (1)`/` (2)`…）；文件系统用硬链接或 `CREATE_NEW` 独占复制，MediaStore/SAF
     用唯一命名 + 全局发布锁，均不覆盖已有文件；
  8. 任何失败清理临时 `.part`/未完成目标并抛出 `下载失败：…`；取消（协程）清理后传播。
- 文件名：`<title> - <artist>`（清洗非法字符/控制字符/首尾空白与点、Windows 保留名加前缀、stem ≤120
  字符且 ≤200 UTF-8 字节；两者空时用 `<source_id>-<id>`，最终回落 `tuneunseal-track`）+ 推断扩展名。
- 范围边界（不做）：下载管理窗口/历史列表、断点续传、取消队列 UI、歌词下载、独立封面下载、转码、
  账号/登录、自动重试调度；进度以行状态 + 批次通知/进度条呈现。

## 8. UI 导航与设置集成

- 底栏 5 个顶层目的地：`Home` / `Library` / `Online` / `Plugins` / `Settings`（`Routes.ONLINE="online"`，
  图标 `Icons.Rounded.CloudDownload`，标签 `nav_online`，`TOP_ROUTES` 含全部 5 项）；在线页为独立路由，
  非占位。
- 在线页空态：`NOT_INSTALLED` → 标题/说明 + 主按钮“前往插件管理”（直接导航到 `Routes.PLUGINS`）；
  `DISABLED_OR_INVALID` → 停用/无效提示 + 同一入口；有可用插件时显示来源选择与搜索区。
- 插件刷新：`PluginsScreen` 在安装/卸载/启停后调用 `onPluginsChanged` → `viewModel.refreshOnlineSources()`；
  `TuneUnsealApp` 在进入 `online`/`settings` 路由与 ON_START 恢复前台时也刷新，确保列表/可用性/有效选择
  立即反映插件变化（停用/卸载来源消失，限制与选择保留）。
- 设置页：`SettingsScreen(onlineSettingsSlot)` 在插件区后渲染 `OnlineSettingsSection`（在线搜索来源/限制 +
  下载目录）；SAF 选择器在 `TuneUnsealApp` 的 `rememberLauncherForActivityResult(OpenDocumentTree)` 处理，
  只在 `takePersistableUriPermission` 成功且 URI 合法时保存（`setOnlineDownloadDir`），恢复/失败分别显示
  `settings_download_dir_restored` / `settings_download_dir_invalid`。
- 通知权限：在线播放/下载前如为 Android 13+ 且未授权，先走现有 `POST_NOTIFICATIONS` 请求流程
  （`onOnlinePlay` 请求；下载不阻塞，未授权时静默降级）。
- 响应式：在线页内容最大宽度 1100dp 居中；横向 360dp/411dp 使用卡片布局，≥840dp（如 800dp 横屏/平板
  按实际宽度）使用表格式列，1600dp 宽屏时内容居中限宽；来源 `FlowRow` 自动换行；按钮/行内控件
  `heightIn(min=48dp)`；1.3x–2.0x 字体缩放下文本可换行/省略且触控目标不缩小。
- 明暗主题：全部使用 Material3 `colorScheme`（无硬编码颜色），`TopAppBar` 使用 `surfaceContainer`；
  表面/边框/选中态在浅色与深色下均使用主题角色。
- 无障碍：交互控件 ≥48dp；图标按钮/复选框有本地化 `contentDescription`（行选择/播放/下载/全选/显示不可播
  开关）；分组标题 `semantics { heading() }`；错误/状态横幅使用 `ErrorBanner`/`InfoBanner`（含语义文本）；
  不可播行降低透明度并显示文本标签而非仅靠颜色；列表项在窄屏支持整行点击播放。
- 双语：在线页与设置文本在 `core:designsystem` 的 `values/strings.xml` 与 `values-zh-rCN/strings.xml`
  各新增 70 条 `online_*` 与 15 条 `settings_*` 键（含新增 `online_show_hidden_cd`/`online_select_all_cd`）；
  通知文本在 `app` 的 en/zh 各新增 9 条 `download_notification_*`（含独立渠道描述）；`nav_online` 双语；`StringResourceParityTest`
  校验键集合与 `%1$s` 占位符一致。状态/错误消息来自 `core:online` 的中国语文案或本地化资源，缺失元数据
  占位符与隐藏计数通过资源本地化渲染。

## 9. 测试与验证

### 9.1 自动化测试映射（OS-01..OS-09）

| 规则 | 主要测试（类：#用例） | 覆盖要点 |
| --- | --- | --- |
| OS-01 | `OnlineSourcesTest`（来源发现/排序/停用过滤/可用性分类/清单文本检测） | 有效且启用+`online-search` 才出现；按 id/name 排序；无效/停用/缺失分类；`PluginManager` 扫描接入 |
| OS-02 | `ModelTest`（设置清洗/选择/限制/下载目录/SAF URI 校验）、`OnlineUiStateTest`（限制钳位/来源名）、`DownloadDirPlanningTest` | 未设置全选、主动全不选、未知 ID 保留、去重、5–50 钳位、SAF URI 合法性、`planDownloadDir` 默认/回落/非法 |
| OS-03 | `OnlineUiStateTest`（`canStartSearch`、校验消息映射由 `OnlineSourcesTest` 覆盖）、`DownloadDirPlanningTest`（`SearchGenerationTracker`） | 空查询/无插件/停用/无来源提示；搜索中忽略；代际过期事件不生效；`onlineQueueItemId` |
| OS-04 | `OnlineServiceTest`（`search ...` 7 例：增量预览/顺序/失败隔离/顺序错误/全失败/空查询与空选择短路/隐藏映射/预算上限保留阶段性行/忽略无效探测；`resolve` 回退/元数据与 `plugin_data`/拒绝异常大小等 6 例） | 阶段 A 并发增量事件；单源失败隔离与可读错误；全失败；阶段 B 预算与无效 resolve 忽略；resolve 回退与 `plugin_data` 透传 |
| OS-05 | `OnlineContractTest`（尺寸/格式/筛选/隐藏/试听识别）、`OnlineSourcesTest`（隐藏计数/可见集/面板状态）、`OnlineUiStateTest`（占位符/筛选/隐藏/选择/空态辅助） | 占位符与未知歌手/专辑；不可播与 `trial_clip` 隐藏与显示开关；隐藏摘要计数；多关键词 AND/字段前缀/中英文冒号/大小写不敏感；全选仅可见可播；选择裁剪 |
| OS-06 | `OnlineServiceTest`（`acquire` 8 例：缓存命中不请求、任意已知扩展、忽略 `.part`、Content-Type 推断扩展、短文件/失败清理、错误包装、`plugin_data` 往返）、`OnlineDownloadsTest`（FNV-1a 向量、缓存键相关）、`OnlineNetGuardTest`（私网/回环/DNS 固定/重定向/超限/超时） | 缓存路径与 hash 仅由 source+id 计算；命中不发请求；≤100 MiB/≥32 KiB 与失败清理；`plugin_data` 透传；直连 HTTP 防护 |
| OS-07 | `DownloadDirPlanningTest`（11 例）、`ModelTest`（SAF URI 与 `download_dir` 清洗）、`OnlineDownloadsTest`（文件目录创建/临时文件/唯一发布/并发不碰撞）、`OnlineUiStateTest` | API 29+ MediaStore 默认、API 28 应用私有回落、SAF 自定义与解码、非法值回落、唯一命名/不覆盖、`.part` 临时文件 |
| OS-08 | `OnlineDownloadsTest`（文件名清洗/保留名/长度/扩展名/非音频 Content-Type/唯一编号/硬链接或独占创建/并发发布）、`OnlineServiceTest`（下载 9 例：写标签嵌封面+`plugin_data`、封面失败仅警告/不支持容器警告、Content-Type 扩展与唯一命名、URL/格式别名、校验失败无临时/部分文件、resolve 失败回退、并发同名不同文件）、`OnlineDownloadQueueTest`（10 例：成功/失败/进行中去重/每批 3 并发上限/失败隔离与汇总+封面警告/批内与进行中去重/空与全部进行中/清除完成行/scope 取消清理残留批次与行/已取消 scope 入队不残留活跃状态）、`OnlineDownloadServiceLifecycleTest`（6 例：重叠启动更新最新 `startId` 并按最新 id 停止、完成通知按序号只发一次、通知权限拒绝不补发、不活跃启动跳过前台、前台启动失败按最新 id 停止并重置观察器、重叠入队→队列排空→按最新 id 停止）、`OnlineDownloadNotificationsTest`（4 例快照/进度/完成）、`CoverEmbedderTest`（4 例：MP3/FLAC/WAV/MP4/OGG 嵌入、替换旧封面、不支持容器与缺失文件不改字节、损坏 MP3 无临时残留） | 校验顺序与失败清理；封面嵌入/警告；3 并发、去重、失败继续、汇总；重叠 startId 停止、完成通知去重、取消清理；前台通知快照；文件名与不覆盖 |
| OS-09 | 公开侧无真实 `.tupkg`：`PluginManagerOnlineGateway` 通过 `PluginManager` 真实扫描/启用状态与插件调用契约测试覆盖；真实 5 插件联调需私有环境（见 §10） | 见 §10 未验证项 |
| 导航/UI/字符串 | `TopDestinationNavigationTest`（5 个顶层目的地含 `online`）、`StringResourceParityTest`（en/zh 键与占位符）、`OnlineUiStateTest`（展示辅助） | 第 5 入口路由；双语一致；展示逻辑 |

本地全量 `testDebugUnitTest`：**638** 用例全部通过，其中 M5 新增 **121** 例（`core:online` 76、`core:library`
+4、`app` +32、`feature:online` +9）；M1–M4 的 517 例无回归。

### 9.2 质量门禁（本地执行）

- `./gradlew :app:assembleDebug`：通过（debug APK）
- `./gradlew testDebugUnitTest`：638 tests, 0 failures（M5 新增 121，M1–M4 的 517 无回归）
- `./gradlew lintDebug`：0 errors（仅既有/次要警告：版本提示、`InlinedApi`（`dataSync`/通知常量，minSdk 28）、`UseKtx`、`PluralsCandidate` 等）
- `./gradlew sbom` + `python3 tools/generate_third_party_notices.py --check`：通过（146 组件）
- `python3 tools/sensitive_scan.py`：通过（公开仓库无 `.tupkg`/密钥/私有标记/真实插件信息）
- `python3 tools/test_sensitive_scan.py`：17 tests OK

### 9.3 模拟器验证（隔离专用 AVD）

使用隔离专用测试 AVD `tuneunseal_verify_api34`（API 34，x86_64，google_apis，1080×2400@420dpi；不使用
日常模拟器）。截图、`uiautomator` XML、日志与设备/权限信息保存在 PRODUCT-195 交付评论的附件清单中，
不提交到仓库。实际执行的模拟器检查：
- 在线页空态（无插件）与“前往插件管理”跳转到插件页；英文与中文（`cmd locale set-app-locales`）、
  深色主题（设置 `theme=dark`）、字体缩放 1.3x/1.5x 截图；
- 设置页“在线搜索”与“下载目录”两节：默认 `Download/TuneUnseal`、选择目录（SAF 选择器 →
  `ALLOW` 持久授权）后立即保存为“自定义 / Download/tuneunseal-smoke”、`settings.json` 持久化
  `download_dir` 为 SAF tree URI、“恢复默认”清空并回到默认；中英文截图；
- 安装合成 `online-search` 插件 `com.example.smoke.online`（由公开 allowlisted `echo_abi` wasm 夹具
  本地打包，不入库/不附加到 issue）：在线页出现默认全选音源；空关键词校验“请输入关键词”；
  `Clear all` + 搜索校验“至少勾选一个音源”；搜索返回 echo 数据时单源错误隔离并显示可读契约错误；
  在插件管理停用该插件后在线页切换为“在线搜索插件未启用”并隐藏旧结果；重新启用后音源恢复且持久化
  的选择保留；
- `dumpsys package` 确认合并清单仅新增 `FOREGROUND_SERVICE_DATA_SYNC`（无存储/媒体/位置/录音权限），
  `allowBackup=false` 保持。

未在公开侧验证（如实披露）：
- **真实 5 个官方 `.tupkg` 联调（OS-09）**：私有插件仓库与 `.tupkg` 不进入公开仓库/CI，本执行环境无
  私有仓库访问凭据，因此搜索/resolve/播放缓存/下载/封面嵌入对真实 5 插件的端到端联调**未验证**；需要
  在具备私有仓库凭据与本地构建产物的环境安装 5 个插件后执行（记录插件版本与 SHA-256、各源成功或可读
  错误、单源失败不影响其它源）。
- **真实网络环境的上游接口/风控差异**：由插件与上游决定，与桌面一致，不属于宿主缺陷。
- **模拟器上的真实搜索/播放缓存/下载/通知/MediaStore 发布未验证**：合成插件仅返回 ABI echo（无真实
  曲目），无法驱动结果列表/选择/下载；生产 `OnlineNetGuard` 屏蔽回环与私网，模拟器也不能用本地
  MockWebServer 作为音频源。这些路径由 `OnlineServiceTest`/`OnlineDownloadsTest`/`OnlineDownloadQueueTest`/
  `OnlineDownloadNotificationsTest`/`DownloadDirPlanningTest` + 代码审查覆盖，需要在具备真实公网音源
  （或真实插件）的真机/手工环境验证，包括 MediaStore `Download/TuneUnseal` 可见性、前台服务常驻/完成
  通知、退后台继续、3 并发下载与封面内嵌/警告。

## 10. 验收清单（OS-01..OS-09）

> 本清单记录实现与本地验证证据，不等同于里程碑验收结论；M5（PRODUCT-194）尚未验收，最终验收以
> 项目所有者确认为准。OS-09 真实 5 插件联调保持未勾选（需私有环境独立验证）。

- [x] OS-01 音源发现过滤有效/启用/含 `online-search`，显示名与 source_id 正确，按 id/name 排序；停用/
      卸载后刷新消失（单测）
- [x] OS-02 `online_sources`/`online_sources_set`/`online_limit` 同键同规则、默认全选、主动全不选持久化、
      5–50 钳位、去重、未知 ID 保留（单测）
- [x] OS-03 空查询/无插件/停用/无来源校验提示；搜索中忽略重复；代际隔离旧结果；新搜索重置选择与下载
      行状态并保留筛选/显示开关（单测 + 代码审查）
- [x] OS-04 阶段 A 每源并发增量预览、单源失败隔离、全失败提示、阶段 B 最多 12 路共享 15s 预算、单次
      6s 超时、resolve 超时回退（单测）
- [x] OS-05 列字段与占位符、跨源不去重、默认隐藏不可播/`trial_clip`、隐藏摘要、显示不可播、多关键词
      字段筛选与清除、仅全选可见可播行（单测）
- [x] OS-06 缓存优先（命中不请求）、`<cache>/remote/<source_id>/<hash>.<ext>`、≤100 MiB 预检、<32 KiB
      清理、`plugin_data` 透传、先缓存后播放、下载不删缓存（单测）
- [x] OS-07 API 29+ `MediaStore.Downloads/Download/TuneUnseal`、API 28 应用私有回落、SAF 自定义+持久授权、
      设置页/在线页显示生效路径与默认/自定义状态、选择目录立即保存并提示、恢复默认、非法值回落（单测 +
      模拟器，模拟器结果见交付记录）
- [x] OS-08 单曲/批量、每批 3 并发、进行中去重、失败不中断、`.part`、校验（HTTP 2xx/Content-Length 一致/
      ≤100 MiB/≥32 KiB/拒绝非音频 Content-Type）、唯一不覆盖命名 ` (n)`、封面嵌入失败仅 `cover_warning`
      （“已下载，但封面嵌入失败”）、失败清理、前台 `dataSync` 服务与进度/完成通知（单测 + 代码审查）
- [ ] OS-09 真实 5 个官方 `.tupkg` 联调：**未验证**（私有插件仓库凭据缺失；合成来源与契约/运行时已由单测
      与 M4 运行时测试覆盖）
- [x] 导航与设置集成：第 5 个顶层 `Online` 入口、空态“前往插件管理”、插件变更刷新、设置页在线/下载节、
      通知权限流程（单测 + 编译 + 模拟器，模拟器结果见交付记录）
- [x] 双语（en + zh-rCN 键/占位符一致）、明暗主题、无障碍语义、360/411/800/1600dp 响应式与 1.3x–2.0x
      字体缩放（实现 + 单测/代码审查；模拟器截图见交付记录）
- [x] 文档：`docs/m5-design-spec.md`、`docs/parity-differences.md`、`README.md`
- [x] 质量门禁：debug 构建、638 单测、lint 0 errors、SBOM/notices、敏感扫描与扫描回归测试通过
