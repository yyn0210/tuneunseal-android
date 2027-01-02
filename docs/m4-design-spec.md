# TuneUnseal Android M4 设计规格（插件宿主 v2 与插件管理）

> 适用范围：M4（PRODUCT-185），功能矩阵 PH-01..PH-14。基线：桌面公开基线 v0.6.1 的
> `docs/plugin-spec.md` v2（仅作规范参考，未复制任何私有插件内容）、`docs/m0..m3-design-spec.md`
> 与《TuneUnseal Android 全量对齐方案》§2.5、§3、§5.6。本里程碑交付 `.tupkg` 包校验与安装、
> Android Keystore 保护的 secret、ABI v2 宿主函数（http/log/config/secret/file）、权限/审计/配置持久化、
> 声明式 Compose 插件 UI 与插件管理页，以及仅在 debug 构建存在的宿主调用调试入口。
> 在线搜索编排与 5 个音源插件联调/下载（M5）、自动更新（M6）、法律与真机验收（M7）不在本文范围内。
>
> 已确认决策：**D3** 沿用 Chicory 1.7.5；**D-FILE** 每个授权目录映射为独立虚拟根 `/grants/<index>/<relative>`；
> **D-ASK** 前台弹窗、后台无前台 Activity 时拒绝并审计；**D-CLI** 不提供 release 终端 CLI，仅 debug 构建提供
> ADB/instrumentation 调试入口；**secret** 主密钥使用 Android Keystore（AES-256-GCM，fail-closed，不随系统备份
> 或设备迁移）。Manifest 仅新增 `android.permission.INTERNET`，`allowBackup="false"` 保持不变；不引入
> WebView/HTML/JS 插件界面、不引入 FFmpeg；公开仓库/文档/测试夹具/CI 只使用合成示例，不包含真实 `.tupkg`、
> keystore、私钥、凭据、真实插件 ID/主机白名单/哈希或私有仓库信息。

## 1. 模块与代码布局

| 模块 | 内容 |
| --- | --- |
| `core:model` | `PluginManifest.kt`（v2 清单解析/校验、`ui.config` schema 子集、host 通配与最严匹配、`PluginGrants` 归一化、`min_app_version` 与 semver、CLI 命令名校验/冲突）；`PluginCli.kt`（CLI 参数/输出限制、`resolvePluginCliCommand`、可见命令） |
| `core:plugin-host` | `pkg/PluginPackage.kt`（`.tupkg` 安全解包与预解析）；`runtime/ChicoryPluginRuntime.kt`（Chicory 1.7.5、WASI、ABI、trap/超时/内存隔离、`log` 收集）；`host/PluginManager.kt`（扫描/安装/卸载/启停/授权/配置/secret/审计/调用/调试 CLI）；`host/PluginPermissions.kt`（权限清单解析与 ACL 模型）；`net/PluginHttpHostImpl.kt` + `net/NetGuard.kt`（OkHttp 宿主、重定向逐跳校验、私网阻断、DNS 固定、审计）；`file/PluginDocumentIo.kt` + `file/PluginFileHostImpl.kt`（D-FILE 虚拟根 + SAF/应用私有文档 IO）；`secret/PluginSecretVault.kt` + `secret/AndroidKeystoreSecretCipher.kt`；`audit/PluginAuditLog.kt` |
| `feature:plugins` | `PluginsScreen.kt`（插件管理页：安装向导、列表、无效状态、启停、卸载二次确认、权限编辑/撤销全部、配置表单、动作、最近审计、槽位渲染；扫描/安装/卸载/授权/配置/secret 等管理器操作在 `Dispatchers.IO` 执行并显示加载/错误态）；`PluginConfigForm.kt`（`ui.config` 表单控件）；`PluginPermissionPromptController.kt`（D-ASK 前台弹窗控制器：超时、始终允许持久化结果与失败反馈）；`PermissionPromptController.kt`（`PluginPermissionPromptHost` Compose 弹窗）；`res/values` + `res/values-zh-rCN`（en 默认 95 条 + zh-rCN 95 条）；`PluginStringsParityTest` 校验双语 key/占位符一致 |
| `app` | `PluginHostWiring.kt`（进程级单例：`Store`、Android Keystore cipher、SAF/私有文档 IO、`PluginPermissionPromptController`、`PluginManager`；`PluginHostWiringRules` 承载始终允许的可持久化判断/全匹配模式持久化，可注入保存函数用于失败测试）；`TuneUnsealApp.kt`（第 4 个底栏入口 `Plugins`、`plugins` 路由、`PluginPermissionPromptHost`、前后台状态联动；设置页 `settings.section` 槽位动作结果经 snackbar 反馈）；`feature:settings` 设置页新增插件管理入口与 `settings.section` 槽位；`app/src/debug/.../PluginCliDebugReceiver.kt`（仅 debug 源集的 ADB 调试 receiver，受 debug-only `signature` 权限保护）；`app/src/debug/AndroidManifest.xml` 仅 debug 合并 `DEBUG_PLUGIN_CLI` signature 权限与 receiver |
| 依赖 | 新增 `okhttp 4.12.0`（运行时宿主 HTTP）、`mockwebserver 4.12.0`（仅单测）、`androidx.documentfile 1.0.0`（SAF 文档 IO）；均登记于 `gradle/libs.versions.toml`、CycloneDX SBOM 与 `THIRD_PARTY_NOTICES.md`（146 个组件，全部 Apache-2.0） |

## 2. 包与清单（PH-01 / PH-02）

### 2.1 `.tupkg` 布局与限制

- ZIP 根目录必须包含 `plugin.json`（≤512 KiB，严格 UTF-8）与入口 wasm（默认 `plugin.wasm`，清单 `entry` 可改为根目录下其它 `.wasm` 文件名）；可选仅 `icon.png`、`README.md`、`LICENSE`（以及清单 `icon` 声明的根目录文件，且该文件必须存在）。
- 限制（`PluginPackageLimits`）：≤64 个文件条目、包字节 ≤64 MiB、单文件/解压后总大小 ≤64 MiB、清单 ≤512 KiB；不包含目录条目、重复条目（大小写不敏感判重）、隐藏/绝对/含 `..`/`/`/`\` 的条目名；任何解压条目的实际读取字节超过其上限立即失败（防止 zip bomb）。
- 扩展名必须为 `.tupkg`（大小写不敏感）；安装向导通过 SAF `ACTION_OPEN_DOCUMENT` 选择文件，读取上限 64 MiB。
- 入口 wasm 在预览/安装/扫描时预解析并缓存：必须含 `\0asm` 魔数并通过 Chicory 解析与校验；`PluginManager` 按插件目录缓存不可变 `WasmModule`，每次调用新建 `Instance` + `WasiPreview1`。
- 安装流程：`previewPackage`（不落盘）→ 校验/规范化授权（含 CLI 跨插件重名冲突）→ 写入 `plugins/.staging-<id>-<token>` → 旧目录改名为 `plugins/.backup-<id>-<token>` → staging 原子重命名为 `plugins/<id>` → 写入 `plugin-permissions/<id>.json` → 追加 `install` 审计（`detail=overwrite=true|false`）；仅成功后才删除 backup。任一步失败回滚：优先尝试恢复旧目录（成功则清理 backup）；若恢复失败则**保留 backup** 并抛出指明 backup 目录的可读错误，同时清理已写入的部分目标目录与 staging，缓存失效；扫描忽略 `.staging-*`/`.backup-*` 隐藏目录。
- 同 ID 已安装时默认拒绝，必须显式 `overwrite=true`（安装向导显示覆盖确认与“未声明旧授权会被丢弃”说明）；覆盖安装清除旧运行时缓存，只保留新清单声明的授权（`normalizePluginGrants`），未声明能力固定 `deny`。
- 扫描 `plugins/<id>/`：目录 stat 指纹（目录 mtime + 根文件 name/isFile/length/lastModified）命中缓存时复用已校验条目并同步启用状态，目录变化或安装/卸载显式失效时重新解析并重建不可变运行时缓存（已删除目录从缓存剔除，无效条目不保留运行时）；损坏目录/缺失或非法 `plugin.json`/缺失入口/非法 wasm 均作为“无效”条目展示原因且可卸载；卸载清理插件目录、`plugin-config/<id>.json`（含 `.corrupt*`）、`plugin-config/<id>.secrets.json`（含 `.corrupt*`）、`plugin-permissions/<id>.json`（含 `.corrupt*`）、`settings.json` 的 `disabled_plugins` 记录，并追加 `uninstall` 审计。目录名做路径穿越防护（拒绝 `/`、`\`、`..`、隐藏名、规范化后不在 `plugins/` 下）。

### 2.2 `plugin.json` v2 校验（`parsePluginManifest` / `validatePluginManifest`）

错误全部为中文 `CoreError.InvalidInput`，逐项拒绝非法样例（`core:model` `PluginManifestTest` 18 例覆盖）：

- 必填：`schema = tuneunseal.plugin.v2`、`api_version = 2`（必须为非字符串 JSON 整数）、`id`、`name`、`version`（semver）、`min_app_version`（semver）。
- `id`：2–40 ASCII 字节，小写字母或数字开头，仅 `[a-z0-9._-]`，不含 `..`（复用 M1-A `validatePluginId` 规则）。
- `name`：trim 后非空且 ≤100 字符；`description` ≤2000 字符；`author` ≤200 字符；`homepage` 可选、trim 后 ≤500 字符且为 `http`/`https` URL；`license` 可选 ≤64 字符；`icon` 可选、根目录纯文件名 ≤64 字符且在包内存在。
- `min_app_version` 与宿主版本比较：`PLUGIN_HOST_APP_VERSION = "0.6.1"`（与桌面基线 v0.6.1 对齐；Android 的 `versionName` 仍为 `0.1.0-dev`），声明版本高于宿主时拒绝并提示所需/当前版本（semver 比较含预发布标签）。
- `capabilities`：子集 `online-search`、`ui`、`cli`，去重且 ≤16 项；声明 `ui` 必须提供 `ui` 区块，反之亦然；`cli` 同理。
- `entry`：根目录纯文件名、≤64 字符、`.wasm` 结尾、不得为 `plugin.json`。
- `permissions`：`network_hosts` ≤64 项，逐项 trim/lowercase/去重；每项为主机名或 `*.` 前缀通配（通配只允许在最左标签、`*.example.com` 不匹配裸域 `example.com`），禁止协议/端口/路径/用户信息/非法标签，长度 ≤253；`file_read`/`file_write` 为可选布尔值。
- `ui`：`placement` 为 `sidebar`、`toolbar`、`settings.section`、`tools.page` 之一；`ui.title` 可选 ≤100 字符；`ui.page.actions` ≤16 项，`id` 为小写字母/数字开头的 2–32 位标识符且不重复，`label` 1–40 字符，`method` 省略时使用 `id`，`description`/`confirm` 各 ≤200 字符。
- `ui.config`（JSON Schema 受支持子集）：`properties` ≤64 项；属性名 `[A-Za-z_][A-Za-z0-9_.-]{0,47}`；`title` ≤60、`description` ≤200、`placeholder` ≤80；类型 `string`（值 ≤8192 UTF-8 字节）、`number`（有限数字，`minimum ≤ maximum`）、`boolean`、`enum`（非空 ≤64 个不重复原始 JSON 值，默认值必须在枚举内）、`path`（`path_type` 为 `file`/`directory`/`any`，值 ≤1024 字符、空值允许、需为绝对路径/URI、不含控制字符与 `..`）、`secret`（禁止清单默认值、禁止 `enum`、值 ≤8192 字节）；`required` 必须是已声明属性且不重复（secret 字段的必填由密钥库满足）；`default` 必须通过字段校验。类型不匹配、未知类型、非法枚举/边界等逐项拒绝。
- `cli`（PH-13 声明部分）：`cli.commands` 1–16 项；`name` 为小写字母/数字开头的 1–32 位 `[a-z0-9_-]`，不得使用保留名（`help version gui plugin plugins update install uninstall enable disable list config status -h --help -v --version`），同插件不得重复；`description` 1–120 字符；`method` 省略时为 `cli.<name>`；`hidden` 为可选布尔值。
- 跨插件 CLI 冲突：安装/预览时检查其它已安装且有效的含 CLI 插件（排除同 ID 覆盖安装自身）；启用中/停用插件声明同名命令均拒绝安装，错误列出冲突命令名。

配置取值校验（`validateConfigValues`/`effectiveConfigValues`/`validateSecretValue`）：`config_get` 与配置表单只输出 schema 默认值叠加已保存且通过校验的非 secret 值；未知键拒绝保存；必填缺失（无默认值、非 secret）拒绝；显式传入的空字符串/空 path 对必填 `string`/`path` 字段同样按缺失拒绝（`缺少必填配置项：<key>`），即使 schema 有默认值（表单保存时省略空值让默认值生效）；secret 字段不允许写入 `plugin-config/<id>.json`；secret 只能写入声明的 secret 键。

## 3. WASM 运行时与 ABI v2（PH-03 / PH-04）

- 运行时为 **Chicory 1.7.5**（`runtime`/`wasi`/`log`/`wasm`），保留 `PluginRuntime` 抽象；`ChicoryPluginRuntime` 使用 `MemoryLimits(initial = ..., maximum = 64 MiB / 65536)`，grow 失败/trap 映射为可读中文错误并说明 64 MiB 上限。
- 每次调用新建 `WasiPreview1`（`WasiOptions` 不设预打开目录/env/args，stdout/stderr 丢弃，stdin 关闭；未手写简化 `poll_oneoff` 桩）、新建 `Instance` 与本次调用独立的 `InvocationHostState`（宿主函数端口/日志状态不跨调用共享），复用不可变 `WasmModule`。WASI 环境被限制为无文件/无环境变量/无参数，确保插件只能通过宿主函数访问外部能力。
- 超时/隔离：每次调用由独立 daemon worker 线程执行，调用方阻塞等待；超时（默认 30 s，可按调用/配置调整）时中断 worker 并在 2 s grace 后放弃等待，后续调用不受影响；单次调用 trap/非法导出/错误信封隔离为本次错误（`PluginCallException` 或 `ok=false` 信封），runtime 仍可继续调用。并发模型为**每次调用独立实例 + 调用级宿主/日志状态隔离，运行时无全局串行锁**（同一不可变 `WasmModule` 可同时支撑多个调用实例）；宿主持久化状态（授权/配置/日志文件）由 `Store`/审计各自加锁保证一致。
- ABI 导出：`memory`、`alloc(i32)->i32`、`free(ptr,len)`、`tuneunseal_call(method_ptr, method_len, params_ptr, params_len)->i32`。信封为 `[u32 LE len][UTF-8 JSON]`；成功 `{"ok":true,"data":...}`、失败 `{"ok":false,"error":{"code","message"}}`。读写 guest 内存校验空指针/越界/长度上限/UTF-8；请求 ≤4 MiB、结果 ≤8 MiB、宿主返回 ≤32 MiB；错误信封映射为中文可读错误；`free` 尽力释放。
- 合成 wasm 夹具（`core/plugin-host/src/test/resources/wasm/`，全部 ≤1024 字节）覆盖 ABI/错误/超时/内存/隔离及宿主函数：`echo_abi.wasm`、`config_only.wasm`、`secret_key.wasm`、`log_once.wasm`、`log_loop.wasm` 等（共 17 个合成 wasm 夹具）；单测使用合成夹具，不含真实插件。

## 4. 宿主函数（PH-05..PH-09）

### 4.1 `http_request`（PH-05）

- 使用 OkHttp 4.12.0；每跳构建无 `Cache`、`proxy(Proxy.NO_PROXY)` 的客户端，不自动跟随重定向，手动处理 301/302/303/307/308（最多 5 跳）。总时限 15 s（每跳剩余时间递减），连接时限 5 s；响应体上限 4 MiB（`Content-Length` 超限或流式读取超限均返回 `response_too_large`）；请求 JSON ≤256 KiB。
- 请求校验：`{"method","url","headers","body"}`；method 仅 `GET`/`POST`/`HEAD`（默认 GET）；url 为绝对 `http`/`https`、≤8192 字符、不含用户信息、主机非空；headers 对象 ≤32 项，名称 ≤64 且为 RFC 7230 token，值必须为字符串、≤4096 字节、不含 CR/LF/NUL；禁止 `host`/`content-length`/`connection`/`transfer-encoding`/`upgrade`/`proxy-connection`/`keep-alive`/`te`/`trailer`；仅 POST 可带 body（≤1 MiB 字符串）。非法协议返回 `unsupported_scheme`，其它请求错误返回 `invalid_request`。
- 每跳权限：按插件 `permissions.network_hosts` 与从磁盘重读的持久化授权做最严匹配（`deny > ask > allow`；多个匹配模式取最严）；无声明匹配返回 `host_not_allowed`；`deny` 返回 `permission_denied`；`ask` 在前台可用时弹窗，后台不可用时返回 `permission_required` 并审计。重定向后的每一跳重新执行白名单/授权/重定向协议解析检查。
- 私网/SSRF 防护（`NetGuard`）：阻断 `localhost`/`*.localhost`/`*.local`/`*.internal`/`*.home.arpa` 主机名；DNS 全部结果逐个校验并阻断回环、私网（RFC1918/IPv6 ULA）、链路本地、未指定、多播、广播、CGNAT `100.64.0.0/10`、`192.0.0.0/24`、基准测试网段 `198.18.0.0/15`、文档/示例网段 TEST-NET-1/2/3（`192.0.2.0/24`、`198.51.100.0/24`、`203.0.113.0/24`）、IPv4 映射/兼容形式，以及 6to4 `2002::/16` 与 NAT64 `64:ff9b::/96` 内嵌 IPv4 地址（提取内嵌 IPv4 后复用同一阻断规则）；任一地址被阻断即拒绝（`blocked_address`）；通过校验的地址列表固定到该跳 OkHttp 客户端（自定义 `Dns`）防止 DNS 重绑定。生产 `HttpPolicy(allowPrivateNetwork = false)`；仅 JVM 单测通过 `HttpPolicy(allowPrivateNetwork = true)` + 注入 resolver 访问 MockWebServer，不访问真实外网。
- **明文 HTTP 披露（平台策略）**：应用 `targetSdk 36` 且未启用 `usesCleartextTraffic`/network security config 例外，Android 平台默认禁止 cleartext HTTP；因此在真机/模拟器上插件 `http://` 请求会被 OkHttp 以平台 cleartext 拒绝并映射为 `http_error` 信封，只有 `https://` 主机可用。JVM 单测在桌面 JVM 上使用 `http://localhost` + MockWebServer（无 Android 平台 cleartext 策略）。这是有意的安全默认，不新增明文例外配置。
- 响应：`{"status","headers","body","final_url"}`（body 按 UTF-8 解码）；网络/超时错误映射 `http_error`/`timeout`；重定向 `Location` 非 `http(s)` 或无法解析返回 `invalid_response`（注意当前实现：非 http(s) 重定向目标返回 `invalid_response`，原始请求的非 http(s) URL 才是 `unsupported_scheme`）；超过跳数 `too_many_redirects`；301/302 对 POST 改为 GET 并去掉 body/`content-type`，303 对非 HEAD 改为 GET，307/308 保持方法与 body。
- 审计：每次调用（含请求校验失败、拒绝、重定向中间跳与最终响应）写入 `plugin-audit.log`，事件 `http`，target 为不含 query/fragment 的 scheme+host+port+path，decision 为 `allow`/`ask_allowed`/`deny`，detail 为最终状态码 `status=NNN`、中间重定向跳 `redirect=NNN`（3xx 状态码）或错误码；重定向 `Location` 非 `http(s)` 或无法解析时返回 `invalid_response` 并写审计（decision 为该跳的 `allow`/`ask_allowed`/`deny`，detail=`invalid_response`）；不记录请求体、请求头值或响应内容。

### 4.2 `log`（PH-06）

- 每条日志带 `[debug|info|warn|error|log] ` 前缀并经 UTF-8 安全截断到 ≤`maxLogMessageBytes` 字节（默认 4096）：不切断多字节字符、不产生替换符 U+FFFD，截断时追加 `…(已截断)` 标记且整行字节数不超过上限（上限极小无法容纳标记时只保留合法 UTF-8 前缀）。`log` 是尽力而为的遥测：guest 指针/长度非法、越界或读取失败不会使插件调用失败，而是记录带前缀的 `…(已截断)` 占位行；`PluginRuntimeLimits.require` 要求 `maxLogMessageBytes > 0`。
- 单次调用最多 200 条且累计 ≤32 KiB（按 UTF-8 字节计，为截断标记预留条目与字节空间）；超限后停止收集并在末尾追加 `(日志过多，已截断)` 标记，最终条数与总字节仍不超限；日志只随调用结果返回/在动作结果弹窗中展示，不包含宿主注入的 secret 明文；磁盘不持久化插件日志。

### 4.3 `config_get`（PH-07）

- 返回 `{"ok":true,"data":{"config":{...},"secret_keys":[...]}}`：`config` 为 schema 默认值叠加已保存且通过校验的非 secret 值；**不包含 secret 值**；`secret_keys` 仅列出该插件已存储且 schema 声明为 `secret` 的键名（排序）。响应 JSON ≤16 KiB，超限返回 `config_too_large` 并审计拒绝。
- `plugin-config/<id>.json` 由 `Store.savePluginConfig` 原子写入，损坏/非对象文件走 `.corrupt` 备份回退为空对象；读取校验失败的字段回退到默认值/忽略；配置保存走 `validateConfigValues`。
- 审计事件 `config_get`（`target=config`，decision `allow|deny`）。

### 4.4 `secret_get` 与密钥存储（PH-08）

- 请求 `{"key":"..."}`；仅接受 `ui.config` 中声明为 `secret` 的键，未声明键返回 `permission_denied` 并审计 `detail=not_declared`；缺失/非法 key 返回 `invalid_request`；请求 JSON ≤8 KiB。
- 值存于 `plugin-config/<id>.secrets.json`（`{"version":1,"entries":{"<key>":{"nonce":"b64","ciphertext":"b64"}}}`），AES-256-GCM（12 字节随机 nonce、128 位 tag），AAD 绑定 `<plugin_id>:<key>`。明文仅存在于内存中的调用路径，不写入 JSON/日志/审计；secret 值 ≤8192 字节。写入采用同目录临时文件 + `FileChannel.force(true)` fsync + 原子 move（不支持原子 move 时回退普通 move），失败时删除临时文件，避免半写文件。
- 生产主密钥由 `AndroidKeystoreSecretCipher` 在 `AndroidKeyStore` 中创建/加载不可导出 AES-256-GCM 密钥（别名 `tuneunseal.plugin.secrets.master.v1`，StrongBox 可选且失败时不强求，`setRandomizedEncryptionRequired(true)`）；Keystore 不可用或密钥创建/初始化失败时 fail-closed：`secret_get` 返回 `secret_unavailable` 并审计 `detail=keystore_unavailable`，不会降级为明文或磁盘密钥。
- **损坏 vs 不可用分类**：仅明确的数据损坏（密文短于 16 字节 tag、base64/nonce 格式非法、`AEADBadTagException`/认证失败、AAD 不匹配）归类为 `SecretCipherCorruptException`：读取时把文件备份为 `.corrupt`（重复损坏递增编号）并视为未设置；Keystore/Provider 不可用或其它未预期异常归类为 `SecretCipherUnavailableException`：fail-closed 抛出不可用错误，**保留原密文文件且不转存 `.corrupt`**，也不写入明文。
- 备份/迁移：`allowBackup="false"` 保持，Keystore 主密钥不随系统备份或设备迁移；跨设备/恢复出厂/清除数据后旧密文无法解密（视为未设置并使该文件转存 `.corrupt`）；管理页 secret 控件只显示“已设置/未设置”，只提供“保存密钥/清除密钥”，永不回显当前值。
- 已存储但未命中时返回 `{"value":null}` 并审计 `detail=miss`；命中 `detail=hit`；审计只记录插件 ID/键名/decision/detail，不记录值。

### 4.5 `file_request`（PH-09，D-FILE）

- 请求 `{"op":"read"|"write"|"list","path":"/grants/<index>/<relative>","content_base64":"..."}`；请求 JSON ≤24 MiB；`op` 仅 read/write/list；path 1–1024 字符、必须以 `/` 开头、不含控制字符/NUL/反斜杠；按 `/` 分段后空段、`.`、`..` 全部拒绝（`path_not_allowed`）。
- **D-FILE 独立虚拟根**：持久化授权目录列表中的第 `index` 个目录（0 起）映射为 `/grants/<index>/<relative>`；`<relative>` 为空表示目录根（仅 list 有效；read 返回 `invalid_request`，write 返回 `path_not_allowed`）；`index` 为负、非数字或 ≥ 已授权目录数返回 `path_not_allowed`；映射顺序与 `plugin-permissions/<id>.json` 的 `directories` 列表顺序一致。每个虚拟根只对应一个 SAF tree URI 或应用私有 `filesDir/plugin-files` 子目录，无法通过虚拟路径访问授权根之外的内容。
- 授权目录类型：`AndroidPluginDocumentIoProvider` 接受 `content://` 的 SAF tree URI（`DocumentFile.fromTreeUri`，需用户通过 `ACTION_OPEN_DOCUMENT_TREE` 持久化授权）或应用私有 `filesDir/plugin-files` 下的目录路径/`file://` URI；拒绝外部任意文件系统路径。单测通过 `MapDocumentIoProvider` / `FileDocumentIo` 注入临时目录。
- 声明与授权：未声明 `file_read`/`file_write` 固定 `permission_denied` 并审计；`deny` 返回 `permission_denied`；`ask` 且无已授权目录时返回 `path_not_allowed`（并提示前往“设置 → 插件管理”添加授权目录）；`ask` 且有目录时：前台可用则弹窗（允许本次/拒绝），后台不可用返回 `permission_required` 并审计；允许本次不持久化。`allow`/`ask` 都按持久化目录列表定位虚拟根。
- 目录/文件逃逸防护：`FileDocumentIo` 解析每段时校验 canonical 路径位于根内，拒绝符号链接目录/叶子（list 中符号链接显示 `kind="symlink"` 且不跟随）；`AndroidSafDocumentIo` 只按 `DocumentFile.findFile` 逐段查找，不跟随外泄路径；单测覆盖 `..`、`.`、`//`、反斜杠、超范围 index、NUL、超长路径、符号链接目录/叶子逃逸。
- 操作与限制：read 最多 16 MiB，返回 `{"content_base64","size"}`；write 的 Base64 解码后 ≤16 MiB，返回 `{"size"}`，创建缺失父目录（`FileDocumentIo`/SAF `createDirectory`），拒绝覆盖目录或通过符号链接写入；SAF 覆盖写采用“临时文件写完 → 删除旧文件 → 重命名”并带直接重写回退（SAF 无原子 rename）；list 最多 500 项，返回 `{"entries":[{"name","kind":"file|dir|symlink|unknown","size"}]}`。错误码包括 `not_found`、`invalid_request`、`file_too_large`、`path_not_allowed`、`io_error`。
- 审计事件 `file_read`/`file_write`/`file_list`：target 为虚拟路径（≤1024 字符），decision `allow|ask_allowed|deny`，detail 为 `ok size=N`/`ok entries=N` 或错误码；不记录文件内容。

## 5. 权限、审计与配置持久化（PH-10 / PH-11）

### 5.1 授权模型与保存校验

- `plugin-permissions/<id>.json` 复用 M1-A `PluginGrants`/`FileGrant` 桌面 schema：`network` 为清单主机模式到 `allow|ask|deny` 的映射；`file_read`/`file_write` 为 `{mode, directories}`。
- 加载：每次调用从磁盘重读授权并经 `normalizePluginGrants` 合并清单默认值：清单声明的网络主机默认 `allow`；未知主机模式被丢弃；未声明文件能力固定 `deny`；声明了文件能力默认 `ask` 且无目录；目录列表按桌面 `normalizeFileGrant`/`validateFileGrant`：非 `allow` 模式丢弃目录，`allow` 需 1–32 个去重且非空目录（≤1024 字符、绝对路径/URI、无控制字符与 `..`），并通过 `GrantDirectoryChecker` 校验（SAF 持久化 tree URI 或可访问的应用私有 `plugin-files` 目录）；损坏/非法授权文件由 `Store` 走 `.corrupt` 回退到默认值。
- 保存：`updateGrants` 校验未知网络主机拒绝、网络模式按清单主机顺序补齐（缺省 `allow`）、文件授权按声明校验/规范化目录（`allow` 需目录且目录必须通过 checker），原子保存并追加 `grants` 审计（仅记录数量与模式，不记录目录完整列表外的敏感信息）；`revokeAllGrants` 将所有声明主机与文件能力设为 `deny` 并清空目录。
- 每次 HTTP 请求/每一跳、每次文件请求都从磁盘重读授权，因此在管理页修改或撤销后立即生效；覆盖安装写入新授权（向导中用户可逐项选择模式与目录），未声明能力被丢弃；被停用插件在调用入口直接拒绝并审计/返回错误（运行中端口也以 `permission_denied` 拒绝）。
- 运行时“最严匹配”：请求主机可能匹配多个清单模式（如 `api.example.com` 同时匹配 `*.example.com` 与 `api.example.com`），取 `GrantMode` 中最严者（`DENY` > `ASK` > `ALLOW`）。通配 `*.example.com` 不匹配裸域 `example.com`。
- 始终允许持久化（`PluginPermissions.kt` 的 `matchingNetworkPatterns`/`canPersistAlwaysAllowNetwork`/`persistAlwaysAllowNetwork`）：只有当请求主机匹配的所有清单模式当前有效授权均为 `ASK`（无重叠 `DENY`、请求主机已声明）时才提供“始终允许”；持久化时把所有匹配的已声明模式都设为 `ALLOW`（避免 `*.example.com` 与 `api.example.com` 一个 ALLOW 一个 ASK 导致后续仍弹窗或更严模式残留），再经 `normalizePluginGrants` 归一化并重读确认有效授权为 `ALLOW` 才视为成功。
- **已知模型张力（沿用桌面 schema 语义，未自行改变固定决策）**：桌面 `normalize_file_grant`/`validate_file_grant` 对非 `allow` 模式丢弃 `directories`，因此持久化为 `ask` 的文件授权没有目录；`PluginFileHostImpl` 在 `ask` 下也要求先有已授权目录，无目录时返回 `path_not_allowed`（提示先在管理页添加目录），只有授权对象携带目录时前台 `ask` 弹窗才会触发。当前实现保持该桌面语义；`docs/parity-differences.md` 与本 issue 交付记录中如实披露。用户可在管理页把模式切到 `allow` 并选择 SAF/私有目录（或安装向导选择），`ask` 的前台弹窗路径由单测覆盖（直接传入带目录的授权给文件宿主）。

### 5.2 权限前台询问（D-ASK）

- `PluginPermissionPromptController`（`feature/plugins/PluginPermissionPromptController.kt`）实现 `PermissionPrompter`：`pending: StateFlow<PendingPermissionPrompt?>` 发布待决请求，`alwaysAllowFailed: StateFlow<Boolean>` 暴露“始终允许”持久化失败；`foregroundAvailable` 仅由 `TuneUnsealApp` 在 `Lifecycle.Event.ON_RESUME` 置 true、`ON_PAUSE`/`ON_STOP` 置 false 并取消未决弹窗；`PluginHostWiring` 以进程级单例把同一 controller 传给 `PluginManager`。`PluginInvocation` 带 `interactive` 标记，`PluginManager.callPlugin(..., interactive = false)`/`runCliCommand` 使用 `PermissionPrompter.NON_INTERACTIVE`，即使前台 Activity 可见也不会弹窗。
- 前台可用：`confirm(request)` 发布请求后由 `PluginPermissionPromptHost`（`PermissionPromptController.kt`，挂载于应用根）渲染 `AlertDialog`（显示插件 ID 与请求摘要：网络主机 / 读取文件虚拟路径 / 写入文件虚拟路径）。提示超时 `DEFAULT_PROMPT_TIMEOUT_MILLIS = 25 s`（短于运行时 30 s 调用超时），超时未响应按拒绝处理；“允许一次”仅本次放行（不持久化）；“始终允许”仅当 `PluginHostWiringRules.canPersistAlways` 为真（网络请求、主机已声明、所有匹配模式当前有效为 `ASK`）时显示，点击后在 `Dispatchers.IO` 调用 `onAlwaysAllow` 把所有匹配模式持久化为 `allow`；持久化成功才关闭弹窗并放行本次，失败（返回 false 或异常）**保持弹窗打开**并显示 `plugins_perm_always_failed` 错误文案，不静默放行或关闭；“拒绝”、关闭弹窗、返回键、后台取消与超时均拒绝。拒绝网络请求审计 `detail=user_denied`；拒绝文件请求审计 `detail=permission_denied`。
- 后台/无前台 Activity（包括调试 CLI 非交互调用与后台线程）：`isAvailable()` 为 false，`ask` 不弹窗，直接返回 `permission_required`（文件/网络）并写 `deny` 审计；前台恢复后由用户到“设置 → 插件管理”处理授权（错误文案提示管理入口）。启动页/弹窗文案为 en + zh-rCN（`feature:plugins` 各 95 条，`PluginStringsParityTest` 校验）。

### 5.3 审计 `plugin-audit.log`

- 位置 `<dataDir>/plugin-audit.log`，JSON Lines，每行 `{ts_ms, plugin_id, event, target, decision, detail?}`（`detail` 缺失时省略；字段做 JSON 转义，单字段 ≤512 字符截断）。HTTP 审计 detail 包含 `status=NNN`、中间重定向 `redirect=NNN` 与错误码（如 `invalid_response`）。
- 事件：`http`、`file_read`、`file_write`、`file_list`、`config_get`、`secret_get`、`grants`、`install`、`uninstall`（调试 CLI 额外记录 `cli`）。decision 取值 `allow`/`ask_allowed`/`deny`/`ok`。
- 轮转：写入前若活动文件大小 + 新行 > 2 MiB，删除旧备份并把活动文件重命名为 `plugin-audit.log.1`（保留 1 份）；读取 `recent(limit)` 按 rotated 后 active 顺序读取并按原始顺序返回最后 `limit` 条，跳过损坏/无法解析的行；审计写入失败不影响插件调用（best-effort）。
- 严禁记录 secret 明文、完整请求体、响应体或文件内容；HTTP target 去除 query/fragment，文件 target 仅虚拟路径，文件 detail 仅 `size=N`/`entries=N`，secret 仅键名与 `hit|miss`。管理页展示最近 60 条（时间 `MM-dd HH:mm:ss`、插件 ID、事件、decision、detail）。

### 5.4 配置与启停持久化

- 非 secret 配置：`plugin-config/<id>.json`（`Store.savePluginConfig`/`loadPluginConfig`，2 空格 pretty JSON，≤512 KiB，原子写 + `.corrupt` 回退）；管理页表单保存前经 `validateConfigValues` 校验（必填 `string`/`path` 显式空值按缺失拒绝）；表单保存时省略空字符串/空 path 值以让 schema 默认值生效；number 输入非数字在前端提示并阻止保存。
- Secret：`plugin-config/<id>.secrets.json` 由 `PluginSecretVault` 以临时文件 + fsync + 原子 rename 写入，权限仅应用私有目录；`clear`/卸载同时清理密文与 `.corrupt*`。
- 启停：`settings.json` 的 `disabled_plugins` 字段（M1-A 已有 schema，兼容旧文件）：`PluginManager.setEnabled(pluginId, enabled)` 经 `Store.saveSettings(settings.withPluginEnabled(...))` 持久化；停用插件仍在管理页可见且可重新启用/卸载；`callPlugin`/`runCliCommand` 对停用插件返回中文错误（“插件已停用，请在‘设置 → 插件管理’中启用”）并拒绝其所有宿主函数。

## 6. 声明式 UI 与插件管理页（PH-12 / PH-14）

### 6.1 插件管理入口与页面结构（`PluginsScreen.kt`）

- **入口**：底部导航第 4 个顶层目的地 `Plugins`（图标 `Extension`，路由 `plugins`，en/zh 标签“Plugins/插件”）；设置页“插件”分区提供“插件管理”入口（`settings_section_plugins` + `settings_plugins_title/desc`，点击 `navigateTop(Routes.PLUGINS)`）。首页不渲染空入口；M5 的在线搜索预留槽位不在 M4 占用。
- **页面结构**（Material3 `Scaffold` + `TopAppBar`，返回按钮带 `contentDescription`，内容在 `CenteredContent` 中并受 `pageHorizontalPadding()` 约束）：
  1. 顶部信息横幅（`plugins_info_storage`：secret 由 Android Keystore AES-256-GCM 加密、不随备份迁移；Android 无终端 CLI，仅 debug 构建有调试入口）。
  2. 操作结果/错误横幅（可关闭）与扫描失败横幅。
  3. “安装插件（.tupkg）”按钮 → 安装向导。
  4. 空状态（无插件时）或插件列表分区（每条插件之间 `HorizontalDivider`）。
  5. 已声明 UI 的插件入口分区（`PluginEntriesSection`，仅当至少一个有效且已启用插件声明了 UI 且存在可渲染内容时显示；无 UI 声明插件不渲染空入口）。
  6. 最近审计分区（最多 60 条，空时显示“暂无审计记录”）。
- **列表条目字段**（`PluginCard`）：名称（标题，`heading()` 语义，最多 2 行省略）、状态（启用/已停用/无效）、ID、版本、作者、描述、能力（`online-search`/`ui`/`cli`，空则“无”）、网络主机列表（空则“无”）、文件读取权限与文件写入权限（显示当前 grant 模式；未声明显示“无”）、无效原因错误横幅（`ErrorBanner`）、启用开关（仅有效插件显示；切换调用 `setEnabled` 并刷新）、权限展开/收起按钮、卸载按钮。
- **无效状态**：目录缺少 `plugin.json`、清单非法/超限、入口缺失或不是合法 wasm/超过大小限制等均显示为“无效插件”+原因，禁用启停开关，但保留“卸载”按钮可清理。
- **卸载二次确认**：首次确认（说明会移除插件、配置、加密密钥、授权与停用记录）→ 二次确认（说明不可撤销）→ `manager.uninstall` → 成功横幅并刷新；取消/关闭恢复原状态。使用共享 `ConfirmDialog`。
- **权限编辑**（展开条目后 `GrantEditor`）：加载授权/保存/撤销在 `Dispatchers.IO` 执行并显示加载失败/保存中状态；每个声明网络主机一组 `FilterChip`（允许/每次询问/拒绝）；声明了 file_read/file_write 时各一组模式 Chips + 授权目录列表（“添加目录…”通过 `ACTION_OPEN_DOCUMENT_TREE` 选择并调用 `takePersistableUriPermission` 持久化读写授权；“移除目录”从列表删除）；`allow` 且无目录/校验失败时提示或显示错误；“应用权限”调用 `updateGrants` 并显示“权限已保存/保存失败”；“撤销全部权限”先弹确认对话框（说明全部主机与文件权限将设为拒绝并清空目录），确认后调用 `revokeAllGrants`。非 `allow` 模式下目录列表按桌面语义不持久化（UI 仍允许先选目录但保存归一化会丢弃，已在 5.1 披露）。
- **配置表单**（`PluginConfigForm`）：仅在清单声明 `ui.config` 时显示；进入时在 `Dispatchers.IO` 加载 effective config 与 secret 状态（显示加载中/加载失败与重试提示）；按属性顺序渲染标题/描述与对应控件；“保存配置”在 IO 线程调用 `saveConfig`，校验错误以 `plugins_config_failed: <原因>` 展示；无 schema 或属性为空时显示“此插件未声明可配置项”（不显示空表单）。
- **插件页面操作**（`PluginActionButtons`）：渲染 `ui.page.actions`（最多 16 个）为按钮（label 文字 + 可选 description）；带 `confirm` 的动作先弹确认对话框；点击后在 `Dispatchers.IO` 读取 effective config 并调用 `manager.callPlugin(manifest.id, action.methodName, params={"action":"<id>","config":{effective non-secret config}})`（与桌面 `docs/plugin-spec.md` 一致，`action` 为动作 id 字符串）；结果弹窗展示：成功时 `data` 的 pretty JSON（成功标记），失败时 `插件错误 (code): message`，超时/trap 等致命调用错误显示“插件调用失败: …”，并列出本次调用收集的插件日志（`Logs`）；关闭返回列表。设置页 `PluginSettingsSlots` 的动作结果/错误经 `onShowMessage` 回调到应用根 snackbar 反馈。
- **最近审计**：见 5.3；每次刷新页面/操作后重新读取。

### 6.2 安装向导（`InstallPreviewDialog`）

1. 点击“安装插件（.tupkg）” → `ActivityResultContracts.OpenDocument`（MIME `*/*`，扩展名/内容由 `previewPackage` 校验，失败在页面横幅显示“安装失败: 原因”）。
2. 读取文件上限 64 MiB → `manager.previewPackage(bytes, fileName)` 完成 ZIP/清单/wasm/CLI 冲突校验但不写盘。
3. 预览对话框展示：名称、版本、ID、作者、描述、能力；若同 ID 已安装则显示覆盖警告（现有版本、将替换并丢弃未声明授权，确认按钮变为“覆盖并安装”）；权限区逐项展示：每个网络主机一组模式 Chips（默认 `allow`）、`file_read`/`file_write` 各一组模式 Chips（默认 `ask`）与目录列表/添加目录（SAF tree picker + 持久化授权）。
4. 确认（安装/覆盖并安装）→ `manager.installPackage(bytes, fileName, overwrite = 同 ID 存在, initialGrants = 向导选择)` → 成功横幅“已安装 名称 版本”并刷新；失败在对话框内 `ErrorBanner` 与页面横幅同时展示原因（不写入磁盘）。取消/关闭不写入。
5. 导出/导入与卸载清理语义见 §2.1。

### 6.3 声明式 UI 槽位映射

| `ui.placement` | Android 映射 | 渲染器 |
| --- | --- | --- |
| `sidebar` | 底部导航“Plugins”页的“插件条目”分区（`PluginEntriesSection`）显示该插件 `ui.title`（缺省为名称）与声明的 `page.actions` 动作按钮；配置表单在管理页该插件卡片的“配置”区渲染（`PluginCard` → `PluginConfigForm`） |
| `toolbar` | 同 `sidebar` 的“插件条目”分区（移动端无桌面式顶栏工具条，映射到 Plugins 页内条目区；不新增未声明的顶栏按钮） | `PluginEntriesSection` + `PluginActionButtons` |
| `settings.section` | 设置页“插件”分区之后的 `PluginSettingsSlots` 槽位：每个有效且已启用的 `settings.section` 插件渲染一个 `SettingsSection(title = ui.title 或名称)`，内含配置表单（若声明 `ui.config`）与动作按钮（若声明 `page.actions`），随设置页滚动 | `PluginSettingsSlots` + `PluginConfigForm` + `PluginActionButtons` |
| `tools.page` | 同 `sidebar` 的“插件条目”分区，动作按钮作为工具页入口/操作（移动端以页面内分区承载，不打开 WebView/HTML）；配置表单位于管理页插件卡片 | `PluginEntriesSection` + `PluginActionButtons` |

- 所有字符串来自宿主布局/字符串资源，插件仅提供声明性清单数据（标题、标签、确认文案、schema）；**不渲染 HTML/JS，不使用 WebView**；`PluginManifest` 解析阶段已拒绝未知字段之外的 HTML 注入面（标签作为纯文本渲染）。
- 无 UI 声明（未声明 `ui` 能力/`ui` 区块）的插件不渲染空入口：`PluginEntriesSection` 仅在存在有效、已启用且 `ui.placement != settings.section` 的插件时显示该分区；`PluginSettingsSlots` 仅在至少一个有效、已启用且 `ui.placement == settings.section` 的插件时渲染分区，无此类插件时不渲染任何空分区/标题。管理页本身对每个已安装插件始终可用（含无效插件），其配置/权限/动作仅在展开有效插件卡片时出现（无效插件只显示原因与卸载）。未声明 `ui` 区块的插件仅在管理页列表出现，不进入条目区/设置槽位。
- 动作/配置/secret 的调用全部经宿主 `PluginManager`，遵循权限与审计（动作调用内触发的 `http_request`/`file_request`/`secret_get` 等同样弹窗/拒绝/审计）；动作调用在 `Dispatchers.IO` 协程中执行（不阻塞主线程），等待前台授权弹窗期间 UI 保持可响应。

### 6.4 `ui.config` 表单控件（`PluginConfigForm.kt`）

| 类型 | 控件与行为 |
| --- | --- |
| `string` | 单行 `OutlinedTextField`，placeholder 来自 schema；空值不写入（必填时保存触发宿主“缺少必填配置项”错误） |
| `number` | 单行文本输入，按 `toDoubleOrNull` + 有限性校验；非法显示“请输入有效数字: <key>”并阻止保存；通过后写入 JSON number，由宿主按 `minimum`/`maximum` 再校验 |
| `boolean` | 行内 `Switch`（48dp 触控），保存为 JSON boolean |
| `enum` | `FilterChip` 行（选中态），保存为枚举对应原始 JSON 值 |
| `path` | 文本 `OutlinedTextField` + “浏览…”按钮：`path_type=file` 用 `ACTION_OPEN_DOCUMENT`（`OpenDocument`，MIME `*/*`）选单文件，`directory`/`any` 用 `ACTION_OPEN_DOCUMENT_TREE`；选择后调用 `takePersistableUriPermission`（写权限失败时回退只读授权）；值经宿主 `validatePathValue` 校验（绝对路径/URI、≤1024、无控制字符与 `..`）；空值保存时省略 |
| `secret` | **只写不读**：只显示“已设置/未设置”状态标签；`PasswordVisualTransformation` 输入新值，“保存密钥”调用 `setSecret`（AES-GCM 加密入库）后清空输入框并置为已设置，“清除密钥”调用 `clearSecret` 并置为未设置；永远不回显现有值，也不出现在配置文件/`config_get`/日志/审计中 |

### 6.5 权限“每次询问”前台弹窗与后台默认拒绝

- 弹窗（`PluginPermissionPromptHost` 挂载于应用根 `Scaffold` 内容区，覆盖所有页面）：标题“插件权限请求”，正文“插件 <id> 请求：<摘要>”；按钮“允许一次”（主按钮）、“始终允许”（仅当请求为网络且所有匹配模式当前有效为 `ASK` 时显示）、“拒绝”；“始终允许”把所有匹配的已声明主机模式持久化为 `allow`，持久化失败时弹窗保持打开并显示 `plugins_perm_always_failed` 错误文案；“允许一次”仅放行本次调用；点击外部/返回/进入后台取消并按拒绝处理；等待期间插件调用在后台线程阻塞，最长 25 s（`DEFAULT_PROMPT_TIMEOUT_MILLIS`，短于 30 s 调用超时）。
- 后台（无前台 Activity / 调试 CLI 非交互 / 屏幕关闭应用停止）：不弹窗，`ask` 解析为拒绝 + `permission_required` 错误 + `deny` 审计；下次前台恢复后由用户到插件管理修改授权；不实现后台悬浮窗或通知内授权。调试 CLI 通过 `PluginInvocation.interactive=false` 强制使用 `PermissionPrompter.NON_INTERACTIVE`，即使应用前台可见也不弹窗。

### 6.6 Secret 存储与备份/迁移说明（用户可见）

- 管理页顶部信息横幅与 `docs/parity-differences.md` 明确：secret 使用 Android Keystore 中的不可导出 AES-256-GCM 主密钥加密，密文位于应用私有目录；`allowBackup="false"`，secret 不随系统备份/设备迁移/换机恢复；清除应用数据、卸载重装或恢复出厂后需重新输入 secret；Keystore 不可用时 fail-closed 拒绝读写并提示，不写明文。UI 只允许设置或清除 secret，不提供查看明文。

### 6.7 双语、主题、无障碍、响应式与字体缩放

- **双语**：默认英文 `feature/plugins/src/main/res/values/strings.xml` 与 `values-zh-rCN/strings.xml` 各 95 条同 key/占位符；`feature:settings` 与 `core:designsystem` 新增文案均成对提供（en + zh-rCN）；JVM `StringResourceParityTest`（designsystem）与 `PluginStringsParityTest`（feature:plugins）校验 key 集合与格式占位符一致。插件清单自带的名称/标签/描述按插件作者提供文本原样显示（不翻译）。
- **主题**：全部页面使用 `MaterialTheme.colorScheme` 语义色（`surface`/`onSurfaceVariant`/`primary`/`error`）与 M1 设计令牌；不硬编码颜色；深/浅主题由应用根主题切换，弹窗/横幅/Chip/按钮在深浅主题下均使用 Material3 容器色。
- **无障碍**：交互控件均为 Material3 组件（默认 ≥48dp 触控目标：`Button`/`OutlinedButton`/`TextButton`/`Switch`/`FilterChip`/`IconButton`）；返回按钮 `contentDescription=返回/Back`；设置入口 `contentDescription=插件管理`；标题使用 `semantics { heading() }`；状态以文本呈现（启用/已停用/无效，非仅颜色）；网络主机/文件权限/动作结果/审计记录均有可读文本；焦点顺序遵循布局顺序（顶部返回 → 安装 → 列表 → 条目 → 审计）；错误横幅在页面顶部并可关闭；弹窗使用 `AlertDialog` 自带聚焦与读屏语义。插件作者提供的标签无长度/语言限制（≤40/200 字符上限）。
- **响应式**：内容使用 `CenteredContent`（宽屏最大宽度约束）与 `pageHorizontalPadding()`，`Column`/`fillMaxWidth`/`verticalScroll` 自适应 360dp、411dp 手机与 800dp、1600dp 宽屏；文本 `maxLines`/`TextOverflow.Ellipsis` 防止长名称溢出；按钮行在窄屏自动换行由行内 `FlowRow`/间距处理（GrantEditor 模式 Chips 使用可换行行布局，见 `ModeChips`）；宽屏下由应用根 `wide` 布局提供 taskbar/内容约束，管理页保持可滚动单列（不拉伸出超长行宽）。
- **字体缩放**：全部 `Text` 使用 Material3 排版并允许系统 `fontScale` 缩放（不固定 `sp`/像素高度）；按钮/输入框使用 `heightIn`/内边距而非固定高度；2.0x 字体缩放下标题、权限列表、配置表单与动作按钮可换行滚动；不截断关键操作文案。

### 6.8 可验收清单（M4 / PH-01..PH-14）

| 编号 | 验收项 | 验证方式 |
| --- | --- | --- |
| PH-01 | `.tupkg` 上限/ZIP 安全解包/预览/staging 原子安装/覆盖确认/扫描（缓存）/卸载/无效状态可卸载/目录布局一致/回滚保留 backup | `PluginPackageTest`（9）、`PluginManagerTest`（16）、模拟器安装/覆盖/卸载/无效目录 |
| PH-02 | `plugin.json` v2 全字段校验、UI schema 子集、主机通配、CLI 保留名与跨插件冲突、非法样例逐项拒绝、必填空字符串/path 拒绝；公开夹具为合成数据 | `PluginManifestTest`（19）、`PluginManagerTest` CLI 冲突、sensitive scan |
| PH-03 | Chicory 1.7.5、完整 `WasiPreview1`（无 dirs/env/args/stdin 关闭）、每次调用新 Instance + 独立 `InvocationHostState`、无全局串行锁、30s 超时、64 MiB `MemoryLimits`、trap/超时隔离、中文错误 | `ChicoryPluginRuntimeTest`（14）、`PluginManagerTest` 超时/错误信封 |
| PH-04 | ABI 导出/信封/空指针越界/UTF-8/结果上限/`free` 尽力释放、日志截断不失败调用 | `ChicoryPluginRuntimeTest`（14）合成 wasm 夹具 |
| PH-05 | `http_request` 校验、最严匹配、重定向手动逐跳复检、NetGuard 私网阻断（含 TEST-NET/6to4/NAT64）+DNS 固定、5s/15s、4 MiB、头限制、无缓存/代理绕过、审计（含 `redirect=NNN`/`invalid_response`） | `PluginHttpHostTest`（11，MockWebServer，无真实外网） |
| PH-06 | `log` `[level] ` 前缀、UTF-8 安全截断 ≤`maxLogMessageBytes`（默认 4096）带 `…(已截断)` 标记、≤200 条/≤32 KiB 带 `(日志过多，已截断)` 标记、非法/超大日志不失败调用、不落敏感值、随结果返回 | `ChicoryPluginRuntimeTest` 日志用例（`log_once`/`log_loop` 合成 wasm）、动作结果弹窗 |
| PH-07 | `config_get` 默认值+保存的非 secret、不含 secret、附 secret 键名、≤16 KiB、`config_too_large` 拒绝并审计、校验回退、原子写+`.corrupt` | `PluginManagerTest` config/secret |
| PH-08 | `secret_get` 仅声明键、≤8 KiB、AES-256-GCM、Keystore 主密钥 fail-closed、数据损坏与不可用分类、fsync+原子写、`allowBackup=false`、明文不入 JSON/日志/审计、UI 只写不读 | `PluginSecretVaultTest`（11）、`PluginManagerTest`、模拟器 UI + 文件检查 |
| PH-09 | `file_request` read/write/list、D-FILE 独立虚拟根、拒绝 `..`/越界/符号链接逃逸、未声明/`deny`/无目录拒绝并审计、24 MiB 请求限制、SAF/私有文档 IO、5 个源插件不依赖 | `PluginFileHostTest`（7，覆盖 read/write/list/越界/未声明/deny/无目录）、模拟器 SAF 目录授权、持久化 URI 与权限摘要更新 |
| PH-10 | 授权 schema/最严匹配/保存规范化/每次调用重读即生效/覆盖丢弃旧授权/`.corrupt` 回退/始终允许全匹配模式持久化（重叠 DENY 不提供、失败保持弹窗并反馈）/允许一次仅当次/25 s 超时/后台拒绝并审计/CLI 强制非交互 | `PluginPermissionsTest`（6）、`PluginManagerTest`、`PluginHostWiringRulesTest`（4）、`PluginPermissionPromptControllerTest`（7）、`PluginHttpHostTest`、`PluginFileHostTest`、模拟器权限编辑/撤销全部、前台弹窗与后台广播拒绝 |
| PH-11 | `plugin-audit.log` JSONL 字段/事件/2 MiB 轮转保留 1 份/跳过损坏行/不记 secret 与内容/管理页最近审计；`disabled_plugins` 持久化；卸载清理 | `PluginAuditLogTest`（6）、`PluginManagerTest`、模拟器审计列表与 `settings.json` 检查 |
| PH-12 | 声明式槽位映射、动作+确认+结果/日志展示、`ui.config` 六类控件（secret 只写、path 按类型 file/tree 选择）、无 HTML/JS/WebView、无 UI 不渲染空入口、设置槽位结果 snackbar 反馈、UI 操作在 IO 线程并带加载/错误态 | 模拟器合成示例插件动作成功/失败、配置/secret/path 表单、静态 APK 审计（无 WebView） |
| PH-13 | CLI 声明校验+跨插件冲突拒绝；release 无 CLI/debug 入口；debug 构建 signature 权限保护的 ADB/instrumentation 调试入口（`run-as`）可调用插件方法且强制非交互 | `PluginManagerTest` CLI、`PluginHostWiringRulesTest`、`aapt2 dump xmltree`/APK 检查 release 无 receiver/permission、模拟器 `run-as ... am broadcast --user 0` 调试调用与普通 shell 广播未送达（result=0、无 receiver 日志） |
| PH-14 | 插件管理页全部结构（列表字段/无效状态/启停/卸载二次确认/权限编辑与撤销全部/配置/动作/审计/安装向导+逐项目权限+目录授权+覆盖确认/设置入口） | 模拟器截图 + UI dump，`StringResourceParityTest`（2）、`PluginStringsParityTest`（1）、lint |

### 6.9 模拟器验收与证据

- 使用隔离专用 AVD `tuneunseal_verify_api34`（API 34，x86_64，google_apis；不使用日常模拟器）；安装 debug APK，通过 ADB 推送**合成示例插件** `.tupkg`（由公开合成清单与 allowlist 合成 wasm 夹具本地打包，不入库、不附加到 issue）到设备 `Download/`，经 SAF 安装。
- 冒烟流程：安装预览（逐项权限+目录授权+覆盖确认）→ 安装成功 → 启用/停用（`settings.json` `disabled_plugins` 持久化）→ 配置保存（含 path 按 `path_type` 的 `OpenDocument`/tree 选择）/secret 设置与清除（只显示已设置/未设置，明文不落盘）→ 动作成功/确认/错误结果 → 权限编辑/撤销全部与摘要刷新 → 前台 `ask` 弹窗（允许一次→网络调用、始终允许→持久化所有匹配模式 → allow 且不重复弹窗、拒绝→`user_denied`）与后台（HOME + 调试广播）拒绝且不弹窗（`permission_required`）→ 无效插件状态与卸载二次确认 → 设置页入口与 `settings.section` 槽位（动作结果 snackbar）→ 调试 CLI receiver（必须先 `adb shell run-as com.janeluo.tuneunseal am broadcast --user 0 -n com.janeluo.tuneunseal/.debug.PluginCliDebugReceiver -a com.janeluo.tuneunseal.DEBUG_PLUGIN_CLI --es command ... --receiver-foreground`，普通 shell 广播因 signature 权限未送达（result=0、无 `PluginCliDebug` 日志））→ 审计与 `plugin-audit.log`/`plugin-permissions`/`plugin-config` 文件检查 → 明暗主题、en/zh-rCN、360dp/800dp/1600dp 与 1.3x/2.0x 字体缩放截图。
- 证据：截图、`uiautomator dump` XML、`dumpsys`/`settings.json`/`plugin-audit.log` 摘录、release APK 权限/组件/wasm 扫描结果随 issue 附件上传并列出清单；`.tupkg` 不进入公开仓库或 issue 附件。
- 覆盖边界（如实披露）：模拟器已验证 SAF 目录授权、持久化 URI 与权限摘要/审计；`file_request` 的 read/write/list 路径（含虚拟根、越界拒绝、未授权拒绝）由 `PluginFileHostTest` 以 fake `PluginDocumentIo` 覆盖，未在模拟器上通过 SAF 实际文件读/写/列目录；前台 `ask` 弹窗已在模拟器验证允许一次/始终允许/拒绝与后台广播拒绝，但真实 5 个音源 `.tupkg` 不在公开仓库/CI 内，未在公开侧联调。
