# TuneUnseal for Android v0.1.1

TuneUnseal Android v0.1.1 是 v0.1.0 之后的首个 **release 签名版**：修复 v0.1.0 发布产物未签名、无法直接安装的问题。本版本应用功能范围与 v0.1.0 相同（M0–M4），自 v0.1.0 以来未修改应用功能代码；**不包含 M5、M6、M7**，其中 M5（在线搜索、5 个音源插件联调、播放缓存与下载）不在 v0.1.1 中。与 v0.1.0 一样，本版本不内置任何音源、第三方协议、密钥或插件包；在线能力只能由用户自行在运行时安装的插件提供。

## 版本信息

- Application ID：`com.janeluo.tuneunseal`
- `versionName`：`0.1.1`（debug 预览包为 `0.1.1-debug`），`versionCode`：`1`
  - `versionCode` 按现有 tag 推送路径的默认值 `1`（与 v0.1.0 相同）。v0.1.0 的 release APK 因未签名不可安装，v0.1.1 是首个已签名、可安装的 release 包。如后续需要递增 `versionCode`，需另行调整 workflow 或通过 `workflow_dispatch` 手动传入 `version_code` 覆盖。
- 设备范围：Android 9+（`minSdk 28`）；`targetSdk 36`、`compileSdk 36`；arm64-v8a 真机与 x86_64 模拟器
- 构建工具链（与 v0.1.0 相同）：JDK 17、Gradle 8.14.3、Android Gradle Plugin 8.13.2、Kotlin 2.2.21
- 发布方式：由 tag `v0.1.1` 推送触发 `.github/workflows/release.yml`（`push: tags: ['v*']`）自动构建并创建 GitHub Release；`workflow_dispatch` 保留为手动重跑入口，同一 tag 的 Release 已存在时 fail-closed（不覆盖）。已发布 Release 正文取自 tag `v0.1.1` 基线 commit `1d8a01597ff6c30ff15683e26d7b0b2e6d5af542` 时的本文件；合并后仓库当前文件在发布后补充了「发布状态」等信息，与 Release 正文不再逐字相同

## 发布状态

- **已于 2027-01-02 发布**：Release [TuneUnseal Android v0.1.1](https://github.com/yyn0210/tuneunseal-android/releases/tag/v0.1.1)（发布时间 `2027-01-02T16:45:03Z`，非 draft、非 prerelease）
- 发布基线：tag `v0.1.1` → commit `1d8a01597ff6c30ff15683e26d7b0b2e6d5af542`（`main`，PR #11 合并 commit，仅新增本发布说明）
- 触发 run：[`53326172143`](https://github.com/yyn0210/tuneunseal-android/actions/runs/53326172143)（**success**）；`main` push CI run `53325910028`（**success**）
- 签名与核对结果：实际 Release 资产共 14 项，与签名路径一致（无 `-unsigned` 资产）；release APK/AAB 签名校验通过，`apksigner` 验证 release APK 签名有效且签名证书与已配置发布证书一致，`jarsigner` 验证 AAB `jar verified`；`sha256sum -c SHA256SUMS.txt` 13 项全部 `OK`

## 签名说明

- 仓库已配置完整的 4 项 release 签名 Secrets：`RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`（仅列 Secret 名称，不包含任何值、密钥内容、证书指纹或本地路径）
- Release workflow 检测到 4 项 Secrets 齐全后自动走签名路径，产出 release 签名可安装的 `tuneunseal-v0.1.1.apk` 与已签名的 `tuneunseal-v0.1.1.aab`；workflow 在发布前会用 `apksigner verify --verbose --print-certs` 校验 APK、用 `jarsigner -verify` 与 `META-INF` 签名块校验 AAB
- 历史 Release v0.1.0 仍保持其发布时的未签名资产，不会重签或覆盖
- `AppConfig.AUTO_INSTALL_ENABLED` 保持为 `false`：应用不会自动安装任何更新包

## 已包含的功能（M0–M4）

- **M0 工程、合规与 CI 基线**：多模块 Gradle 工程、许可证（NO CLAUDE License 1.0，NCL-1.0）与合规文档、CycloneDX SBOM、第三方组件声明、敏感信息 fail-closed 扫描、只读权限 CI。
- **M1 本地曲库**：SAF 目录/单文件导入、元数据解析（MP3/FLAC/MP4/Ogg/WAV 等）、封面缓存、标签编辑与回滚、M3U/M3U8 导入导出、最近播放/收藏/搜索、歌单管理与中英文本地化界面。
- **M2 播放核心与界面壳**：Media3/ExoPlayer 播放引擎、队列/循环/随机、MediaSession 通知与锁屏控制、睡眠定时、播放速度、Player/Queue/Settings 页面。
- **M3 歌词、DSP 与频谱**：LRC 歌词与偏移、沉浸式歌词页、10 段均衡器与 7 组预设、响度均衡、32 段 PCM 频谱。
- **M4 插件宿主 v2 与插件管理**：插件包校验/安装/覆盖安装/卸载、Chicory 1.7.5 ABI v2 运行时、五个宿主函数（http/log/config/secret/file）、权限授权与审计、Android Keystore 保护的 secret 存储、声明式 Compose 插件 UI，以及插件管理页面；调试 CLI 入口仅存在于 debug 构建。

## 本版本尚未包含

- **M5（未包含）**：在线搜索编排、5 个音源插件联调、播放缓存与下载，以及对应的 UI/设置项均不在 v0.1.1 中；`main` 上的 M5 开发不属于本发布。
- **M6 自动更新 v2（未包含）**：`core/update` 与更新 UI 尚未实现；本版本只包含由 tag 推送触发发布的 Release workflow，不包含应用内自动更新。
- **M7（未完成）**：法律文档首启确认流程、真机全量验收与 RC 未完成；部分法律文档仍带 `TODO(Android)` 附录，最终法律审阅待 M7。
- M4 真机（arm64 物理设备）插件运行复测仍待 M7；离线 JVM 测试使用合成 wasm 夹具。

## Release 资产

按当前仓库的签名配置，本版本 Release 已走签名路径并上传以下 14 项资产（**不再包含 `-unsigned` 资产**）；实际资产以 GitHub Release 上传列表和 `SHA256SUMS.txt` 为准：

| 资产名 | 说明 |
| --- | --- |
| `tuneunseal-v0.1.1.apk` | release 签名 APK（R8 压缩 + 资源压缩），**可安装**。 |
| `tuneunseal-v0.1.1.aab` | 已签名的 Android App Bundle。 |
| `tuneunseal-v0.1.1-debug.apk` | **debug 签名预览包**：可安装，仅用于快速预览与验证；包含 debug-only 调试入口（`PluginCliDebugReceiver`，受 debug-only 签名权限保护）、体积更大、可调试，**非生产签名**，不用于正式分发。 |
| `tuneunseal-v0.1.1-sbom-app.json` | `:app` 的 CycloneDX SBOM（`app/build/reports/cyclonedx/bom.json`）。 |
| `tuneunseal-v0.1.1-sbom-plugin-host.json` | `:core:plugin-host` 的 CycloneDX SBOM。 |
| `THIRD_PARTY_NOTICES.md` | 第三方组件声明（146 个组件，全部 Apache-2.0）。 |
| `LICENSE`、`NOTICE`、`PRIVACY.md`、`TERMS.md`、`COPYRIGHT.md`、`TAKEDOWN.md`、`SECURITY.md` | 许可证与合规文档（与仓库根目录一致）。 |
| `SHA256SUMS.txt` | 上述资产（除自身外）的 SHA-256 校验和。 |

### 签名与 debug 预览说明

- 仓库已配置完整 4 项 release 签名 Secrets，因此 Release workflow 走签名路径，产出 `tuneunseal-v0.1.1.apk`（release 签名，可安装）与 `tuneunseal-v0.1.1.aab`（已签名），不再生成 `-unsigned` 资产。
- `tuneunseal-v0.1.1-debug.apk` 由 Android debug key 签名，可安装但仅用于预览；它 debuggable、体积更大，并包含 debug-only 的调试入口，**不是生产签名，不用于正式分发**。
- `AppConfig.AUTO_INSTALL_ENABLED=false` 保持不变：应用不会自动安装任何更新包。

## 校验下载文件

将 Release 资产下载到同一目录后校验 SHA-256：

```bash
# Linux
sha256sum -c SHA256SUMS.txt

# macOS
shasum -a 256 -c SHA256SUMS.txt

# Windows PowerShell（逐个文件）
Get-FileHash -Algorithm SHA256 .\tuneunseal-v0.1.1.apk
```

发布 workflow 在创建 Release 前会核对 APK 的 `versionName`/`versionCode` 与 tag 一致，并在签名路径下用 `apksigner verify --verbose --print-certs` 校验 APK 签名、用 `jarsigner -verify` + `META-INF` 签名块校验 AAB；若同一 tag 的 Release 已存在则 fail-closed 失败。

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

- v0.1.1 公开发布记录：[`docs/releases/v0.1.1.md`](releases/v0.1.1.md)
- v0.1.0 公开发布记录：[`docs/releases/v0.1.0.md`](releases/v0.1.0.md)
- 发布运行手册：[`docs/release-process.md`](release-process.md)
- v0.1.0 发布说明：[`docs/release-notes-v0.1.0.md`](release-notes-v0.1.0.md)

## 合规与隐私边界

- 不内置音源、第三方协议、解密/导出能力或密钥；不含已移除的自定义 JSON 音源。
- 不附带、不分发任何插件包；插件由用户在运行时自行安装并逐项授权。
- 无账号、无遥测、无广告；除用户安装的插件发起的网络请求外，应用仅处理本地数据。
- Release 资产中不包含插件包、keystore、私钥、凭据、真实插件 ID/主机白名单/哈希或私有仓库信息。
- 本应用依据 `LICENSE` 中的 **NO CLAUDE License 1.0（NCL-1.0）** 授权（以 Apache License 2.0 为基础并附加额外条件，非 Apache-2.0/OSI 认可许可证）；第三方组件及其许可证见 `THIRD_PARTY_NOTICES.md`，著作权与使用条件详见 `LICENSE`、`NOTICE` 与 `COPYRIGHT.md`。

## 已知限制（简要）

- AIFF 音频在 Media3 上不受支持（D4 决策 A）：会显示可读错误卡，不崩溃、不引入 FFmpeg。
- `targetSdk 36` 下 Android 平台阻止明文 HTTP，插件只能访问 `https://` 主机。
- 无在线搜索、播放缓存、下载（M5 未包含）；无自动更新 v2（M6 未包含）。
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
