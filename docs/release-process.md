# TuneUnseal Android 发布流程（Release Runbook）

本手册描述如何通过 GitHub Release workflow（`.github/workflows/release.yml`）构建并发布 TuneUnseal Android 版本（如 `v0.1.0`）。按项目所有者 2027-01-02 指示（「监听 tag 推送」），**推送 `vX.Y.Z` tag 即自动触发 workflow 构建并创建 GitHub Release**；`workflow_dispatch` 仅保留为手动重跑入口，同一 tag 的 Release 已存在时 fail-closed（不静默覆盖）。

## 1. 原则与权限边界

- **主触发为 tag 推送**：`release.yml` 以 `push: tags: ['v*']` 为主触发；推送 `vX.Y.Z` tag 即自动构建并发布 GitHub Release。`workflow_dispatch`（输入 `tag`）仅作为手动重跑入口，不会绕过 Release 已存在时的失败保护。
- **最小权限**：workflow 顶层 `permissions: contents: read`；只有 `release` job 授予 `contents: write`（用于创建 GitHub Release 与上传资产）。`ci.yml` 保持只读语义，不因发布改动。
- **environment**：workflow 保留 `environment: release`；当前仓库未配置保护规则，tag 推送后立即自动运行并发布。若后续为其配置 Required reviewers / deployment branch restrictions 等保护规则，tag 推送触发的运行会在发布前等待审批（非预期时请移除相应规则）。
- **fail-closed**：tag 格式（`^v[0-9]+\.[0-9]+\.[0-9]+$`）、tag 存在性、checkout HEAD 与 tag commit 一致、tag 是否位于 `origin/main` 历史、release notes 文件存在性、测试/lint/SBOM/声明检查/敏感扫描、APK 版本名与 versionCode、签名校验、禁止内容检查、Release 资产清单任一不满足都会中止，不创建或覆盖 Release。
- **禁止覆盖已有 Release**：若目标 tag 的 GitHub Release 已存在，workflow 明确失败（包括 `workflow_dispatch` 重跑与 tag 重推），不静默覆盖。
- **公开脱敏**：公开仓库、PR、文档、CI 日志与 Release 资产中不得出现 `.tupkg`、keystore、私钥、凭据、真实插件 ID/主机白名单/哈希、私有仓库地址/路径。敏感扫描必须 0 违规。

## 2. 发布前准备

1. 待发布 PR 已通过代码审查与独立验证并合并到 `main`，`main` 的 push CI 为 success。
2. 确认发布基线与范围：公开仓库中每个版本新增/更新 `docs/release-notes-v<X.Y.Z>.md`（例如 `docs/release-notes-v0.1.0.md`）；workflow 在 tag 对应的提交中查找该文件，缺失即失败。**v0.1.0 不包含 M5**（v0.1.1 同，在线搜索/播放缓存/下载）：tag 必须指向包含本发布 workflow 且不含 M5 的发布基线 commit，且该 commit 位于 `origin/main` 历史中；若 M5 先合入 `main`，项目经理需以本 PR 合并 commit 或 cherry-pick 到发布基线的方式确保 tag 提交不含 M5，并在发布记录中写明。
3. 确认发布基线 commit 与远端状态：`git fetch origin main && git rev-parse origin/main`；如 tag 不直接打在 `main` HEAD 上，核对目标 commit 的 `git merge-base --is-ancestor <commit> origin/main`。
4. 如采用正式签名，先按第 5 节配置好 4 个 Secrets（全部配置才启用签名；缺失或不完整时按未签名路径发布并打印 warning）。
5. 发布前本地可选自检（无签名路径）：

   ```bash
   ./gradlew testDebugUnitTest lintDebug sbom --console=plain
   python3 tools/generate_third_party_notices.py --check
   python3 tools/sensitive_scan.py
   python3 tools/test_sensitive_scan.py
   ./gradlew :app:assembleRelease :app:bundleRelease :app:assembleDebug -PversionName=0.1.0 -PversionCode=1 --console=plain
   ```

## 3. 发布步骤（以 `v0.1.0` 为例）

### 3.1 在发布基线 commit 上创建并推送 tag（触发发布）

由项目经理/维护者在确认后的发布基线 commit 上创建并推送 tag（不通过 workflow 创建，也不使用 force-push）：

```bash
git fetch origin main
git rev-parse origin/main
# 确认目标 commit（v0.1.0：包含 release workflow、不含 M5、位于 origin/main 历史中）
git tag -a v0.1.0 -m "TuneUnseal Android v0.1.0" <release-baseline-commit>
git push origin v0.1.0
git ls-remote origin refs/tags/v0.1.0
```

`git push origin v0.1.0` 会触发 **Release** workflow（`on: push: tags: ['v*']`）。注意：tag 必须是 `vMAJOR.MINOR.PATCH` 格式（正则 `^v[0-9]+\.[0-9]+\.[0-9]+$`）；格式不符（如 `v0.1`、`v0.1.0-rc1`）会在 workflow 首个校验步骤失败；tag commit 必须已经位于 `origin/main` 历史中，从尚未合并的分支打 tag 会被拒绝。

### 3.2 workflow 执行内容

tag 推送触发时 tag 取 `github.ref_name`，`versionCode` 取默认 `1`，`prerelease`/`draft` 均为 `false`。需要手动重跑（例如修复仓库配置或更换 `versionCode`/标记 prerelease）时，可在 GitHub 仓库 → Actions → **Release** → **Run workflow** 使用以下输入：

| 输入 | 必填 | 默认 | 说明 |
| --- | --- | --- | --- |
| `tag` | 是 | — | 已存在于 `origin/main` 上的 tag，例如 `v0.1.0`；去掉前缀 `v` 作为 `versionName`（`0.1.0`） |
| `version_code` | 否 | `1` | Android `versionCode`（正整数）；实际值会打印在工作流日志中 |
| `prerelease` | 否 | `false` | 勾选后 Release 标记为 prerelease |
| `draft` | 否 | `false` | 勾选后 Release 创建为草稿（不上线） |

无论 tag 推送还是手动 dispatch，workflow 依次执行：

1. 解析并校验 tag（push 取 `github.ref_name`，dispatch 取输入 `tag`）与 `versionCode`；检出 `refs/tags/<tag>`（完整历史），确认 tag 存在、`HEAD` 与 tag commit 一致，并确认其为 `origin/main` 的祖先；确认 `docs/release-notes-<tag>.md` 存在。
2. 安装平台/build-tools 36，运行质量门禁：`testDebugUnitTest`、`lintDebug`、`sbom`、`generate_third_party_notices.py --check`、`sensitive_scan.py`、`test_sensitive_scan.py`。
3. 检查签名 Secrets：无 Secrets 或不完整 → 不启用签名（不完整时输出 warning），走未签名路径；4 个 Secrets 齐全 → 在 `$RUNNER_TEMP` 解码 keystore 并签名。
4. 以 `-PversionName=<X.Y.Z> -PversionCode=<n>` 构建 `:app:assembleRelease`、`:app:bundleRelease`、`:app:assembleDebug`。
5. 用 `aapt dump badging` 校验 release APK 的 `versionName=0.1.0`、debug APK 的 `versionName=0.1.0-debug` 且 `versionCode` 一致；签名路径用 `apksigner verify --verbose --print-certs` 校验 APK、`jarsigner -verify` + `META-INF` 签名块校验 AAB；未签名路径确认 release APK 确实未签名。
6. 检查 APK/AAB 内无 `.tupkg`、`plugin.wasm`、keystore/私钥文件，工作区内无残留 keystore；在 `$RUNNER_TEMP/release-assets` 暂存资产并生成 `SHA256SUMS.txt`。
7. 若目标 tag 的 Release 已存在则 fail-closed 失败；否则 `gh release create "$TAG"`（`GH_TOKEN: ${{ github.token }}`，`--notes-file docs/release-notes-<tag>.md`，按输入设置 `--prerelease`/`--draft`，`--verify-tag`）上传全部资产；随后用 `gh release view --json assets` 核对已发布资产与预期清单完全一致。
8. `if: always()` 清理临时 keystore；上传 lint/SBOM 等报告 artifact（`release-reports`，保留 14 天）。

### 3.3 事后核对

发布完成后核对以下项目（建议由非触发者复核）：

- [ ] Release 标题/说明来自 `docs/release-notes-v0.1.0.md`，prerelease/draft 状态符合预期。
- [ ] 资产清单完整：`tuneunseal-v0.1.0-unsigned.apk`（或已签名时的 `tuneunseal-v0.1.0.apk`）、`tuneunseal-v0.1.0-debug.apk`、对应 `.aab`、两个 SBOM JSON、`THIRD_PARTY_NOTICES.md`、`LICENSE`/`NOTICE`/合规文档、`SHA256SUMS.txt`。
- [ ] 下载资产后校验：`sha256sum -c SHA256SUMS.txt` 通过。
- [ ] `aapt dump badging <release.apk> | head -1` 显示 `versionName='0.1.0'`、`versionCode='1'`；debug 包显示 `versionName='0.1.0-debug'`。
- [ ] 签名路径：`apksigner verify --verbose --print-certs <apk>` 显示证书指纹与预期发布证书一致；未签名路径：release APK 无法安装属于预期，直接安装预览请使用 `tuneunseal-v0.1.0-debug.apk`（debug 签名、仅预览）。
- [ ] Release 资产中无 `.tupkg`/keystore/私钥/私有信息；workflow 日志中无密码或 keystore 内容。
- [ ] 在本任务指定的隔离测试设备上，用 debug 预览包做一次冒烟安装/启动（不要使用日常模拟器）。

## 4. 资产命名口径

| 情形 | APK | AAB |
| --- | --- | --- |
| 未配置签名 Secrets（默认） | `tuneunseal-<tag>-unsigned.apk`（未签名，不可直接安装） | `tuneunseal-<tag>-unsigned.aab`（仅用于后续签名准备） |
| 已配置完整签名 Secrets | `tuneunseal-<tag>.apk`（release 签名，可安装） | `tuneunseal-<tag>.aab`（已签名） |
| 始终附带 | `tuneunseal-<tag>-debug.apk`（debug 签名预览包，含 debug-only 调试入口，非生产签名） | — |

无论哪种情形都生成 `SHA256SUMS.txt`（覆盖除自身外的全部上传资产）。其他固定资产：`tuneunseal-<tag>-sbom-app.json`、`tuneunseal-<tag>-sbom-plugin-host.json`、`THIRD_PARTY_NOTICES.md`、`LICENSE`、`NOTICE`、`PRIVACY.md`、`TERMS.md`、`COPYRIGHT.md`、`TAKEDOWN.md`、`SECURITY.md`。

## 5. Release 签名 Secrets（可选）

仓库不保存任何 keystore 或签名密钥文件；未配置 Secrets 时产出未签名 release APK（workflow 的默认未签名路径）。**当前仓库已配置全部 4 项 release 签名 Secrets，v0.1.1 已按签名路径发布**；以下说明保留配置、轮换/清理与未配置/不完整时的行为。若需正式签名，在 GitHub 仓库 Settings → Secrets and variables → Actions 配置以下 4 个 Repository secrets（**全部 4 个齐全才启用签名；缺失或不完整时 workflow 按未签名路径发布并输出 warning**）：

| Secret | 含义 |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | release keystore（JKS/PKCS12）文件的 Base64 编码（单行，无换行） |
| `RELEASE_KEYSTORE_PASSWORD` | keystore 密码 |
| `RELEASE_KEY_ALIAS` | 发布密钥 alias |
| `RELEASE_KEY_PASSWORD` | 密钥密码 |

本地准备（请勿把 keystore、密码或包含密钥的临时文件提交/上传；仅在受控机器上操作）：

```bash
base64 -w0 /secure/path/release.keystore > /secure/path/release.keystore.b64
# 把文件内容填入 GitHub Secret RELEASE_KEYSTORE_BASE64，然后删除临时文件
```

workflow 中的保护措施：

- Secrets 只注入「Prepare optional release signing」与构建步骤的环境变量；GitHub 对日志中的 secret 值做掩码，workflow 自身不打印任何密码/keystore 内容，`keytool -list` 与 `apksigner` 输出均不包含密码。
- 单独校验 keystore 可打开（`keytool -list -storepass:env`），别名/密码错误时在构建前 fail-closed。
- keystore 仅在运行时解码到 `$RUNNER_TEMP/tuneunseal-release.keystore`（`umask 077` + `chmod 600`），不写入工作区、artifact 或 Release；`if: always()` 步骤删除临时文件。
- Gradle 侧（`app/build.gradle.kts`）只有在 4 个输入齐全时才创建 `release` signingConfig；缺省保持未签名，本地直接传入部分输入会 fail-closed 失败，不会静默使用错误签名。
- 构建前后均检查工作区、APK/AAB 内无 keystore/私钥/插件文件。

### 轮换与清理

- **轮换密钥**：生成新的 keystore → 一次性更新 4 个 Secrets（避免长期处于部分配置状态，部分配置会输出 warning 并发布未签名包）→ 在下一个版本 tag 上触发发布并核对 `apksigner` 证书指纹。已发布的历史 Release 资产不会自动重签；如需重签，按新版本发布，不覆盖旧 tag 的 Release。
- **撤销/移除**：在仓库 Secrets 中删除 4 个 Secret（或整体删除），workflow 将回到未签名路径；同时在签名密钥的保管处（如 Play App Signing 或自管密钥库）按密钥管理规定吊销/替换。轮换/清理后检查最近一次 workflow 日志与 Release 资产，确认无旧密钥残留。
- **密钥保管**：keystore 原件与密码只存放在受控密钥库/密码管理器中，与公开仓库分离；不要放进 PR 描述、issue 评论、附件或仓库文件。

## 6. 未签名与 debug 预览口径

- 未配置 Secrets 时，`tuneunseal-<tag>-unsigned.apk` 不能直接安装（Android 拒绝未签名 APK），仅用于体积/内容核对、后续签名或商店上传准备。`AppConfig.AUTO_INSTALL_ENABLED=false` 保持不变。
- 为便于直接安装预览，workflow 始终构建并上传 `tuneunseal-<tag>-debug.apk`。该包由 Android debug key 签名，可安装仅用于预览；它 debuggable、体积更大，并包含 debug-only 的 `PluginCliDebugReceiver` 调试入口（受 debug-only 签名权限保护），**不是生产签名，不用于正式分发**。
- 发布说明与 Release 文案必须如实写明上述差异，不把未签名包描述为可安装，也不把 debug 包描述为正式发布包。

## 7. 触发方式与安全边界

- **主触发**：`push: tags: ['v*']` 按项目所有者 2027-01-02 指示监听 tag 推送；`workflow_dispatch` 仅保留为手动重跑入口。不要添加 `release`、分支 push 等其他自动触发；调整触发方式需项目所有者明确批准。
- **environment 保护规则**：`release` environment 当前无保护规则，tag 推送后立即发布；若配置了 Required reviewers / deployment branch restrictions，tag 推送触发的发布会在审批通过后才继续。需要控制谁能发布时，建议同时通过 tag 权限/分支保护控制 `v*` tag 的推送者，避免 tag 推送长期停在等待审批状态。
- **`ci.yml` 保持只读**：不要在 `ci.yml` 中添加写权限或 Release 步骤。
- **已有 Release 保护**：重复推送 tag 或手动 dispatch 重跑时，若 Release 已存在一律 fail-closed，不覆盖已发布资产。

## 8. 常见失败与处置

| 现象 | 原因 | 处置 |
| --- | --- | --- |
| `Invalid tag` / `version_code` 失败 | 推送的 tag 或 dispatch 输入不符合 `vX.Y.Z` / 非正整数 | 修正输入或删除/重建合法 tag 后重跑（尚未产生发布） |
| 检出或 `Verify tag` 失败 | tag 不存在、HEAD 不一致、tag 不在 `origin/main` 历史中 | 确认 tag 指向合并后的发布基线 commit；不要在未合并分支上发布 |
| `Missing release notes file` | 缺少 `docs/release-notes-<tag>.md` | 先合并对应发布说明后再打 tag/dispatch |
| 质量门禁或敏感扫描失败 | 测试/lint/声明/敏感扫描不通过 | 修复并重新合并 `main`，按新提交重打 tag（或经所有者批准的修复流程），不要绕过门禁 |
| workflow 因 environment 审批停住 | `release` environment 配置了 Required reviewers/分支限制，tag 推送在等待审批 | 在 environment 审批通过后继续；若非预期，移除保护规则后手动 dispatch 重跑 |
| 签名 Secrets 不完整（warning，发布未签名包） | 只配置了部分 Secrets | 如预期为未签名可忽略；需正式签名时补齐 4 个 Secrets 后重新 dispatch（发布新 Release 需先处理既有 Release） |
| `keystore/alias/password could not be opened` | Secret 内容或密码错误 | 在受控环境校验 keystore 后更新 Secrets |
| Release 已存在 | 该 tag 已有 Release | 不覆盖；由项目经理/所有者决定后续版本号或人工处理 |
| 已发布资产与预期不一致 | 上传遗漏或命名变更 | 检查 `release-reports` artifact 与日志，确认原因后按流程补发新版本；不静默覆盖 |
| `gh release create` 已创建 Release/draft，但后续资产上传或资产核对失败 | workflow 非零退出，但该 tag 的 Release 已存在；直接重跑会命中「已有 Release fail-closed」 | 先人工核对并删除该 Release 或 draft（`gh release delete <tag>`，必要时加 `--cleanup-tag` 仅当允许重建 tag），再通过 `workflow_dispatch` 以同一 tag 重跑；**禁止覆盖已有 Release** |

失败恢复说明：若 `gh release create` 已创建 Release（或 draft）后资产上传或资产核对失败，workflow 会以非零退出；此时不要直接重跑（会命中「已有 Release fail-closed」）。恢复步骤为：先人工核对 Release 状态并删除该 Release/draft（`gh release delete <tag>`；若为 draft 也可在 GitHub Release 页面删除），确认 tag 仍指向同一发布基线 commit 且未被删除，再通过 **Actions → Release → Run workflow**（`workflow_dispatch`）以同一 tag 重跑，重跑会重新执行全部门禁并创建新的 Release。禁止覆盖已有 Release。

## 9. v0.1.0 发布记录（2027-01-02）

| 项目 | 值 |
| --- | --- |
| tag | `v0.1.0`（annotated tag，target `189276c9c11eeac5f6ea916f00717f4d2ec5b8e8`，创建并推送于 2027-01-02） |
| 发布基线 commit | `189276c9c11eeac5f6ea916f00717f4d2ec5b8e8`（PR #8 合并后的 `main`：含 release workflow 与文档，M0–M4，**不含 M5**） |
| 触发方式 | 推送 `v0.1.0` tag（`push: tags: ['v*']`） |
| Release workflow run | [`53285807614`](https://github.com/yyn0210/tuneunseal-android/actions/runs/53285807614)，**success** |
| push CI（`main`） | run `53285760101`，**success** |
| GitHub Release | https://github.com/yyn0210/tuneunseal-android/releases/tag/v0.1.0，名称 `TuneUnseal Android v0.1.0`，发布时间 `2027-01-02T10:44:42Z`，非 draft、非 prerelease |
| Release 说明来源 | `docs/release-notes-v0.1.0.md`（已发布 Release 正文取自 tag `v0.1.0` 基线 commit `189276c9c11eeac5f6ea916f00717f4d2ec5b8e8` 时的文件；仓库当前文件在发布后补充了 `## 发布状态` 等信息，与 Release 正文不再逐字相同） |
| 签名结果 | 发布时仓库 0 个签名 Secrets（当时未配置）→ 未签名 release APK/AAB + debug 签名预览包 |

实际 Release 资产（14 项，全部 uploaded；以 GitHub Release 列表与 `SHA256SUMS.txt` 为准）：

- `tuneunseal-v0.1.0-unsigned.apk`（未签名，不可直接安装）
- `tuneunseal-v0.1.0-unsigned.aab`（未签名）
- `tuneunseal-v0.1.0-debug.apk`（debug 签名预览包，非生产签名）
- `tuneunseal-v0.1.0-sbom-app.json`
- `tuneunseal-v0.1.0-sbom-plugin-host.json`
- `THIRD_PARTY_NOTICES.md`
- `LICENSE`
- `NOTICE`
- `PRIVACY.md`
- `TERMS.md`
- `COPYRIGHT.md`
- `TAKEDOWN.md`
- `SECURITY.md`
- `SHA256SUMS.txt`

未生成 `tuneunseal-v0.1.0.apk` / `tuneunseal-v0.1.0.aab`（无完整签名 Secrets，符合第 4 节口径）。公开发布记录见 [`docs/releases/v0.1.0.md`](releases/v0.1.0.md)。

说明：已发布 v0.1.0 Release 正文取自 tag `v0.1.0` / 基线 commit `189276c9c11eeac5f6ea916f00717f4d2ec5b8e8` 时的 `docs/release-notes-v0.1.0.md`（不含 `## 发布状态` 段）。仓库当前 `docs/release-notes-v0.1.0.md` 在发布后（如 commit `8083679`）补充了 `## 发布状态`、资产说明、权限补充、发布记录等信息，与 Release 正文不再逐字相同；其中 `## 发布状态` 段的「仓库当前 0 个签名 Secrets」反映 v0.1.0 发布当时尚未配置签名 Secrets 的状态，不属于已发布的 v0.1.0 Release 正文。当前仓库已配置全部 4 项 release 签名 Secrets，v0.1.1 已按签名路径发布（见第 10 节与 [`docs/releases/v0.1.1.md`](releases/v0.1.1.md)）。

## 10. v0.1.1 发布记录（2027-01-02，签名版）

| 项目 | 值 |
| --- | --- |
| tag | `v0.1.1`（annotated tag，tag 对象 `82878c137a018124954e7d8860a6c609431e82bc` → target `1d8a01597ff6c30ff15683e26d7b0b2e6d5af542`，创建并推送于 2027-01-02） |
| 发布基线 commit | `1d8a01597ff6c30ff15683e26d7b0b2e6d5af542`（PR #11 合并后的 `main`；PR #11 仅新增 `docs/release-notes-v0.1.1.md`，应用功能代码与 v0.1.0 相同，M0–M4，**不含 M5**） |
| 触发方式 | 推送 `v0.1.1` tag（`push: tags: ['v*']`），workflow 解析 `tag=v0.1.1, versionName=0.1.1, versionCode=1` |
| Release workflow run | [`53326172143`](https://github.com/yyn0210/tuneunseal-android/actions/runs/53326172143)，**success** |
| push CI（`main`） | run `53325910028`，**success** |
| GitHub Release | https://github.com/yyn0210/tuneunseal-android/releases/tag/v0.1.1，名称 `TuneUnseal Android v0.1.1`，发布时间 `2027-01-02T16:45:03Z`，非 draft、非 prerelease |
| Release 说明来源 | `docs/release-notes-v0.1.1.md`（已发布 Release 正文取自 tag `v0.1.1` 基线 commit `1d8a01597ff6c30ff15683e26d7b0b2e6d5af542` 时的文件；合并后仓库当前文件在发布后补充了「发布状态」等信息，与 Release 正文不再逐字相同） |
| 签名结果 | 仓库已配置完整 4 项 release 签名 Secrets（`RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`，仅列名称）→ **签名路径**：release 签名 APK/AAB + debug 签名预览包，无 `-unsigned` 资产 |

实际 Release 资产（14 项，全部 uploaded；以 GitHub Release 列表与 `SHA256SUMS.txt` 为准）：

- `tuneunseal-v0.1.1.apk`（release 签名，可安装）
- `tuneunseal-v0.1.1.aab`（已签名）
- `tuneunseal-v0.1.1-debug.apk`（debug 签名预览包，非生产签名，含 debug-only 调试入口，不用于正式分发）
- `tuneunseal-v0.1.1-sbom-app.json`
- `tuneunseal-v0.1.1-sbom-plugin-host.json`
- `THIRD_PARTY_NOTICES.md`
- `LICENSE`
- `NOTICE`
- `PRIVACY.md`
- `TERMS.md`
- `COPYRIGHT.md`
- `TAKEDOWN.md`
- `SECURITY.md`
- `SHA256SUMS.txt`

发布运行内核对（fail-closed）：

- 版本：release APK badging `versionCode='1' versionName='0.1.1'`；debug APK `versionCode='1' versionName='0.1.1-debug'`。
- APK 签名：`apksigner` 验证 `Verifies`、APK Signature Scheme v2、1 signer；证书主体 `CN=TuneUnseal, OU=Release, O=TuneUnseal, C=CN`，证书 SHA-256 与已配置发布证书一致（截断口径 `BF:D9:C7:BB:...:6B:EC`）。
- AAB 签名：`jarsigner -verify` 验证 `jar verified`，签名证书主体与 release 证书一致。
- debug 预览包为 debug 签名。
- `sha256sum -c SHA256SUMS.txt` 13 项全部 `OK`；Release 资产清单 14 项与预期一致；敏感扫描/禁止条目扫描通过。
- 范围：与 v0.1.0 相同的 M0–M4（应用功能代码无变化），不含 M5、M6，M7 未完成；`AUTO_INSTALL_ENABLED=false` 不变。
- `versionCode`：`1` 为现 tag 推送路径默认值（与 v0.1.0 相同）；后续版本 `versionCode` 递增方案待定。v0.1.0 的未签名 release 包不可安装，v0.1.1 是首个可安装的签名 release。
- 历史 Release：v0.1.0 的 14 项未签名资产保持不变，未重签、未覆盖。

公开发布记录见 [`docs/releases/v0.1.1.md`](releases/v0.1.1.md)；v0.1.1 发布说明见 [`docs/release-notes-v0.1.1.md`](release-notes-v0.1.1.md)。
