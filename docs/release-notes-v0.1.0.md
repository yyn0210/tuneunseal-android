# TuneUnseal for Android v0.1.0

TuneUnseal Android 的第一个公开预览版本（v0.1.0）。本版本面向本地优先的音乐播放与插件宿主能力，**不内置任何音源、第三方协议、密钥或 `.tupkg` 插件包**；在线能力只能由用户自行在运行时安装的 WASM 插件提供。

## 版本信息

- Application ID：`com.janeluo.tuneunseal`
- `versionName`：`0.1.0`（debug 预览包为 `0.1.0-debug`），`versionCode`：`1`
- 设备范围：Android 9+（`minSdk 28`）；`targetSdk 36`、`compileSdk 36`；arm64-v8a 真机与 x86_64 模拟器
- 构建工具链：JDK 17、Gradle 8.14.3、Android Gradle Plugin 8.13.2、Kotlin 2.2.21
- Release 构建由 `.github/workflows/release.yml` 在推送 `v*` tag（`push: tags: ['v*']`）时自动触发；保留 `workflow_dispatch` 作为手动重跑入口，同一 tag 的 Release 已存在时 fail-closed（不覆盖）

## 发布状态

- **已于 2027-01-02 发布**：Release [TuneUnseal Android v0.1.0](https://github.com/yyn0210/tuneunseal-android/releases/tag/v0.1.0)（发布时间 `2027-01-02T10:44:42Z`，非 draft、非 prerelease）
- 发布基线：tag `v0.1.0` → commit `189276c9c11eeac5f6ea916f00717f4d2ec5b8e8`（`main`）
- 触发 run：[`53285807614`](https://github.com/yyn0210/tuneunseal-android/actions/runs/53285807614)（**success**）；`main` push CI run `53285760101`（**success**）
- 签名结果：仓库当前 0 个签名 Secrets，因此本次实际发布为**未签名 release APK/AAB + debug 签名预览包**；`tuneunseal-v0.1.0.apk`/`tuneunseal-v0.1.0.aab` 未生成（未配置完整签名 Secrets）
- 实际 Release 资产共 14 项：`tuneunseal-v0.1.0-unsigned.apk`、`tuneunseal-v0.1.0-unsigned.aab`、`tuneunseal-v0.1.0-debug.apk`、`tuneunseal-v0.1.0-sbom-app.json`、`tuneunseal-v0.1.0-sbom-plugin-host.json`、`THIRD_PARTY_NOTICES.md`、`LICENSE`、`NOTICE`、`PRIVACY.md`、`TERMS.md`、`COPYRIGHT.md`、`TAKEDOWN.md`、`SECURITY.md`、`SHA256SUMS.txt`

## 已包含的功能（M0–M4）

- **M0 工程、合规与 CI 基线**：多模块 Gradle 工程、许可证（NO CLAUDE License 1.0，NCL-1.0）与合规文档、CycloneDX SBOM、第三方组件声明、敏感信息 fail-closed 扫描、只读权限 CI。
- **M1 本地曲库**：SAF 目录/单文件导入、元数据解析（MP3/FLAC/MP4/Ogg/WAV 等）、封面缓存、标签编辑与回滚、M3U/M3U8 导入导出、最近播放/收藏/搜索、歌单管理与中英文本地化界面。
- **M2 播放核心与界面壳**：Media3/ExoPlayer 播放引擎、队列/循环/随机、MediaSession 通知与锁屏控制、睡眠定时、播放速度、Player/Queue/Settings 页面。
- **M3 歌词、DSP 与频谱**：LRC 歌词与偏移、沉浸式歌词页、10 段均衡器与 7 组预设、响度均衡、32 段 PCM 频谱。
- **M4 插件宿主 v2 与插件管理**：`.tupkg` 校验/安装/覆盖安装/卸载、Chicory 1.7.5 ABI v2 运行时、五个宿主函数（http/log/config/secret/file）、权限授权与审计、Android Keystore 保护的 secret 存储、声明式 Compose 插件 UI，以及插件管理页面；调试 CLI 入口仅存在于 debug 构建。

## 本版本尚未包含

- **M5（未包含）**：在线搜索编排、5 个音源插件联调、播放缓存与下载，以及对应的 UI/设置项均不在 v0.1.0 中。
- **M6 自动更新 v2（未包含）**：`core/update` 与更新 UI 尚未实现；本版本只包含由 tag 推送触发发布的 Release workflow，不包含应用内自动更新。
- **M7（未完成）**：法律文档首启确认流程、真机全量验收与 RC 未完成；部分法律文档仍带 `TODO(Android)` 附录，最终法律审阅待 M7。
- M4 真机（arm64 物理设备）插件运行复测仍待 M7；离线 JVM 测试使用合成 wasm 夹具。

## Release 资产

实际资产以 GitHub Release 上传列表和 `SHA256SUMS.txt` 为准：

| 资产名 | 说明 |
| --- | --- |
| `tuneunseal-v0.1.0-unsigned.apk` | 未配置发布签名密钥时的 release APK（R8 压缩 + 资源压缩）。**未签名，不能直接安装**，仅用于体积/内容核对与后续签名准备。 |
| `tuneunseal-v0.1.0.apk` | 仅当仓库配置了完整发布签名 Secrets 时生成并上传；release 签名，可安装。v0.1.0 发布时未配置签名 Secrets，因此实际**未生成**。 |
| `tuneunseal-v0.1.0-debug.apk` | **debug 签名预览包**：可安装，用于快速预览与验证；包含 debug-only 调试入口（`PluginCliDebugReceiver`，受 debug-only 签名权限保护）、体积更大、可调试，**非生产签名**，不用于正式分发。 |
| `tuneunseal-v0.1.0-unsigned.aab` / `tuneunseal-v0.1.0.aab` | 对应未签名/已签名的 Android App Bundle；未签名 AAB 仅供后续商店签名准备，不能直接安装。v0.1.0 发布时未配置签名 Secrets，实际只生成 `tuneunseal-v0.1.0-unsigned.aab`，`.aab` 未生成。 |
| `tuneunseal-v0.1.0-sbom-app.json` | `:app` 的 CycloneDX SBOM（`app/build/reports/cyclonedx/bom.json`）。 |
| `tuneunseal-v0.1.0-sbom-plugin-host.json` | `:core:plugin-host` 的 CycloneDX SBOM。 |
| `THIRD_PARTY_NOTICES.md` | 第三方组件声明（146 个组件，全部 Apache-2.0）。 |
| `LICENSE`、`NOTICE`、`PRIVACY.md`、`TERMS.md`、`COPYRIGHT.md`、`TAKEDOWN.md`、`SECURITY.md` | 许可证与合规文档（与仓库根目录一致）。 |
| `SHA256SUMS.txt` | 上述资产（除自身外）的 SHA-256 校验和。 |

### 未签名说明

仓库默认不保存任何 keystore 或签名密钥，因此默认发布路径产出未签名的 `tuneunseal-v0.1.0-unsigned.apk`。Android 无法安装未签名 APK；如需直接安装预览，请使用 `tuneunseal-v0.1.0-debug.apk`（debug 签名，仅预览用途）。只有在仓库配置了全部四个发布签名 Secrets（`RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`）时，workflow 才会签名并生成 `tuneunseal-v0.1.0.apk` 与 `tuneunseal-v0.1.0.aab`；Secrets 缺失或不完整时按未签名路径发布（不完整时 workflow 日志输出 warning）。详见 `docs/release-process.md`。

无论是否签名，`AppConfig.AUTO_INSTALL_ENABLED` 均为 `false`：应用不会自动安装任何更新包。

## 校验下载文件

将 Release 资产下载到同一目录后校验 SHA-256：

```bash
# Linux
sha256sum -c SHA256SUMS.txt

# macOS
shasum -a 256 -c SHA256SUMS.txt

# Windows PowerShell（逐个文件）
Get-FileHash -Algorithm SHA256 .\tuneunseal-v0.1.0-debug.apk
```

发布 workflow 在创建 Release 前会核对 APK 的 `versionName`/`versionCode` 与 tag 一致，并在配置签名时用 `apksigner verify --verbose --print-certs` 校验 APK、用 `jarsigner -verify` + `META-INF` 签名块校验 AAB；若同一 tag 的 Release 已存在则 fail-closed 失败。

## 权限清单

- `android.permission.POST_NOTIFICATIONS`（Android 13+ 通知）
- `android.permission.FOREGROUND_SERVICE`
- `android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK`
- `android.permission.WAKE_LOCK`
- `android.permission.INTERNET`（仅用于插件宿主 `http_request`；应用本身无网络遥测）

除上述 5 项应用权限外，合并后的 APK Manifest 还包含以下由依赖自动声明的权限（不改变权限边界，与 Manifest 一致）：

- `android.permission.ACCESS_NETWORK_STATE` — 由 `androidx.media3:media3-common` 传递声明（Media3 依赖自 M2 引入，M4 基线 APK 已包含）
- `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` — 由 `androidx.core` 自动声明的 signature 权限（合并后带应用包名前缀）

不请求存储、媒体库、位置、电话等权限；本地文件访问仅通过 SAF 授权。`allowBackup="false"`。

## 发布记录

- 公开发布记录：[`docs/releases/v0.1.0.md`](releases/v0.1.0.md)
- 发布运行手册：[`docs/release-process.md`](release-process.md)

## 合规与隐私边界

- 不内置音源、第三方协议、解密/导出能力或密钥；不含已移除的自定义 JSON 音源。
- 不附带、不分发任何 `.tupkg` 插件包；插件由用户在运行时自行安装并逐项授权。
- 无账号、无遥测、无广告；除用户安装的插件发起的网络请求外，应用仅处理本地数据。
- Release 资产中不包含 `.tupkg`、keystore、私钥、凭据、真实插件 ID/主机白名单/哈希或私有仓库信息。
- 本应用依据 `LICENSE` 中的 **NO CLAUDE License 1.0（NCL-1.0）** 授权（以 Apache License 2.0 为基础并附加额外条件，非 Apache-2.0/OSI 认可许可证）；第三方组件及其许可证见 `THIRD_PARTY_NOTICES.md`，著作权与使用条件详见 `LICENSE`、`NOTICE` 与 `COPYRIGHT.md`。

## 已知限制（简要）

- AIFF 音频在 Media3 上不受支持（D4 决策 A）：会显示可读错误卡，不崩溃、不引入 FFmpeg。
- `targetSdk 36` 下 Android 平台阻止明文 HTTP，插件只能访问 `https://` 主机。
- 无在线搜索、播放缓存、下载（M5 未完成）；无自动更新 v2（M6 未完成）。
- 无桌面托盘/全局热键/桌面歌词悬浮层；锁屏不显示歌词。
- 部分法律文档仍包含 `TODO(Android)` 附录，最终文本以 M7 法律审阅为准。
- 更完整的桌面 v0.6.1 对齐差异见仓库 `docs/parity-differences.md` 与 `README.md`。

## 许可证与合规文档

- `LICENSE`（NO CLAUDE License 1.0，NCL-1.0；含 Apache License 2.0 正文）
- `NOTICE`
- `THIRD_PARTY_NOTICES.md`
- `PRIVACY.md`
- `TERMS.md`
- `COPYRIGHT.md`
- `TAKEDOWN.md`
- `SECURITY.md`
