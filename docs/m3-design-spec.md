# TuneUnseal Android M3 设计规格（歌词 / 沉浸歌词页 / DSP 均衡器与频谱）

> 适用范围：M3（PRODUCT-175）。基线：桌面公开基线 v0.6.1、`docs/m2-design-spec.md` 与
> 《TuneUnseal Android 全量对齐方案》§5.5。本规格覆盖：
> LY-01（LRC 解析与时间轴）、LY-02（歌词偏移持久化）、LY-03（沉浸歌词页及其入口）、
> FX-01..05（10 段均衡器、7 预设、响度均衡、Media3 DSP 处理管线、频谱、均衡音效页）。
> 插件（M4）、在线搜索与下载（M5）、自动更新（M6）、法律与真机验收（M7）不在本文范围内。
> 本里程碑不新增存储、网络或 `RECORD_AUDIO` 权限，不引入 FFmpeg，不新增锁屏歌词。

## 1. 领域模型与纯逻辑

### 1.1 歌词（`core/model/.../Lyrics.kt`）

| 类型 / 函数 | 行为 |
| --- | --- |
| `LyricLine(timestampMs, text)` | 单行歌词；时间戳为毫秒 |
| `Lyrics.parse(lrc) / parseLrc(lrc)` | 解析 `[mm:ss]`、`[mm:ss.S]`、`[mm:ss.SS]`、`[mm:ss.SSS]` 时间标签（同一行多个时间标签展开为多行，小数位补齐到毫秒）；忽略 `[ti:]` 等元数据与非时间行（`[offset:]` 不被识别，偏移由用户设置独立管理，与桌面一致）；非数字/越界（秒 > 59）时间标签跳过；输出按时间升序稳定排序，同时间戳保持原始顺序；空文本过滤；兼容 CRLF 与 UTF-8 BOM |
| `Lyrics.activeLineAt(positionMs)` | 二分查找最后一个时间戳 `<= positionMs` 的行；早于首行返回 `null` |
| `Lyrics.activeLineAtWithOffset(positionMs, offsetMs)` | 使用 `positionMs - offsetMs` 查找：正偏移表示歌词延后（显示更早的歌词），负偏移表示歌词提前 |
| `lyricLineEmphasis(index, activeIndex)` | `ACTIVE` / `ADJACENT`（与当前行距离 = 1）/ `DISTANT`；无当前行时全部弱化 |
| `lyricSeekTarget(timestampMs, offsetMs)` | 点击某行时应 seek 到的播放位置 = `timestampMs + offsetMs`（clamp 到 ≥ 0），保证点击后该行立即成为当前行 |
| `lyricScrollTargetIndex(activeLine, lineCount)` | 自动滚动目标：clamp 到 `0 until lineCount`；无有效行或空歌词返回 `null` |
| `adjustLyricOffset(currentMs, deltaMs)` / `clampLyricOffset` | 按步进调整并 clamp 到 `[-10000, +10000]` ms（±10 s），与桌面 `lyrics.rs::clamp_lyric_offset` 一致；`LYRIC_OFFSET_STEP_MS = 500` |
| `formatLyricOffsetSeconds(offsetMs)` | 带符号一位小数并带 `s` 后缀：`+0.5s`、`-1.0s`、`0.0s` |

### 1.2 DSP 与频谱（`core/model/.../DspLogic.kt`、`core/playback/.../dsp/`）

- `DspSettings`（M1 已有持久化模型）：`eqEnabled`、`eqPreset`、`eqGainsDb`（10 项）、`loudnessEnabled`；
  默认 `eqEnabled = true`、`eqPreset = "flat"`、10 段全 0 dB、`loudnessEnabled = false`。
  该默认值下管线**位级直通**（逐字节复制输入 PCM）。`DspSettings.sanitized()` 归一化 10 段增益后
  **按实际增益重算 `eqPreset`**：与某内置预设一致则取该预设 id，否则为 `custom`（外部编辑
  `settings.json` 不会出现「显示 Rock 但增益不符」）。
- `DspLogic.kt` 提供不可变变换：`withEqEnabled`、`withEqPreset`、`withEqBandGain`（clamp 到
  `[-12, +12]` dB，若结果与某内置预设完全一致则自动回到该预设，否则标记为 `custom`）、
  `withLoudnessEnabled`、`resetToDefaults`、`isCustomPreset`。
- 预设（7 个，与桌面 `dsp.rs` 一致）：`flat`、`pop`、`rock`、`jazz`、`classical`、`bass_boost`、
  `vocal`；频点（Hz）：31 / 62 / 125 / 250 / 500 / 1k / 2k / 4k / 8k / 16k。
- `DspProcessor(sampleRate, settings)`（纯 Kotlin/JVM，可单测）：
  - 10 个峰值均衡双二阶滤波器（RBJ peaking EQ），`EQ_Q = 1.41`；每段独立 Direct Form II Transposed
    状态，逐样本处理；**10 段全部执行 DF2T**（0 dB 段的系数为 identity，并非跳过该段）。
  - 响度均衡：阈值 `-12 dB`（线性 `0.25118864315095757`）、压缩比 `4.0`、起始 `5.0 ms`、
    释放 `100.0 ms`、峰值上限 `-1 dBFS`（线性 `0.89125094`）；仅在 `loudnessEnabled` 时启用。
  - 平滑与防爆音（`PARAMETER_RAMP_MS = 10.0`）：预设切换、实时增益拖动、EQ 总开关通过旧/新系数
    在约 10 ms 内线性插值并**保留 DF2T 状态**（不再每次增益变化清零状态）；响度开关通过
    10 ms wet/dry 交叉淡化且响度包络在渐变期间持续；只有渐变全部完成且 EQ/响度均关闭时才进入
    位级直通并清理残留状态；非有限输入按 0 处理。
  - `setSettings` 即时生效（逐缓冲读取设置，不重建播放器；有效 EQ/响度配置变化时启动短渐变而
    不清空滤波器/压缩器状态）；`setSanitizedSettings` 供已 sanitize 的设置避免音频线程重复分配；
    `reset`/`setSampleRate` 清空瞬态状态并直接落到目标系数；支持任意通道数（交错帧逐通道处理，
    EQ 状态逐通道独立，响度检测使用共享的链路峰值包络）。
  - `processMono` / `processInterleaved` 便于 JVM 单测。
- `Spectrum.kt`：自研 radix-2 FFT，`FFT_SIZE = 2048`，Hann 窗；`SPECTRUM_BANDS = 32` 个对数频段，
  范围 `30 Hz – 16 kHz`；幅度归一化到 `0..1`，`DB_FLOOR = -60 dB`；不使用 Android `Visualizer`，
  因此**不申请 `RECORD_AUDIO`**。`SpectrumAnalyzer` 复用 `re`/`im`/`magnitudes`/Hann 窗工作缓冲，
  按采样率缓存 32 段 bin 范围，snapshot 期间不再分配大数组。已知行为：bin 粒度映射下，44.1 kHz
  时第 0、2、4 频段、48 kHz 时第 0、1、3 频段没有落入区间的 FFT bin（bin 宽 21.5/23.4 Hz），
  `bandBinRange` 对这些频段返回 `null`，电平恒为 0（44.1 kHz 与 48 kHz 均只有 29 段有 bin）；
  桌面 `spectrum.rs` 是否采用最近 bin 映射无法核对，已在 `docs/parity-differences.md` 如实记录
  为待核对差异。
- `SpectrumFeed.kt`：环形缓冲区 `RING_CAPACITY = 16384` 样本；音频线程按 PCM 缓冲/固定块
  （`SPECTRUM_CHUNK_FRAMES = 2048`）预先混成单声道 `pushMonoBatch`，**每个块只加一次短锁**，
  锁内仅追加环形缓冲；`snapshot(playing)` 只在锁内把最新 2048 点拷贝到复用 scratch，FFT 在锁外
  用复用的 `SpectrumAnalyzer` 计算（自带 compute 锁）并返回 32 段能量，暂停时返回全 0；
  `clear` 清空环形缓冲与频谱；只在 UI 订阅且可见时按 ~30 fps 调用。

## 2. 音频处理管线（Media3 `AudioProcessor`）

```
ExoPlayer decoders
  → DefaultAudioSink audioProcessorChain
      [ trimming, channelMapping, toInt16, DspAudioProcessor, SilenceSkipping, Sonic ]
  → AudioTrack
```

（以上顺序按 Media3 1.8.0 `DefaultAudioProcessorChain` 实际构造顺序核对：`DspAudioProcessor` 之后
依次为 `SilenceSkippingAudioProcessor`、`SonicAudioProcessor`。）

- `DspRenderersFactory : DefaultRenderersFactory` 覆写 `buildAudioSink`，通过
  `DefaultAudioSink.Builder.setAudioProcessors(arrayOf(DspAudioProcessor))` 注入；
  `setEnableFloatOutput(false)` 保持不变：Media3 1.8.0 在 float 输出路径会跳过
  `audioProcessorChain`，保持 `false` 可保证所有 PCM 源（包括 float/高分辨率解码输出）先转为
  16-bit PCM 再进入本处理器。
- `DspAudioProcessor : BaseAudioProcessor`：
  - 接受 `ENCODING_PCM_16BIT` 与 `ENCODING_PCM_FLOAT`，输出与输入相同编码/采样率/通道数；
    其他编码（如 24-bit packed）抛 `UnhandledAudioFormatException`，由 Media3 优先转换为 16-bit。
  - 旁路条件：`eqEffective` 为 false（`eqEnabled == false` 或 10 段增益全为 0 dB）且 `loudnessEnabled == false`，
    且所有 10 ms 渐变已完成。旁路路径将输入字节**原样逐字节复制**到输出（整块复制，不做任何数值转换），
    同时仍按块将 PCM 混成单声道送入 `SpectrumFeed` 采样，因此频谱在默认设置下也可用。
  - 生效路径：逐帧解码为 float（**对称缩放** `int16 / 32768f`，float 直接取），经
    `DspProcessor.processFrame` 处理（EQ + 响度 + 峰值限制），int16 输出按 `* 32768f` 四舍五入后
    clamp 到 int16 全范围 `[-32768, 32767]`（-32768/32767 可无损往返）。
  - `setDspSettings(settings)` 为 `@Volatile` 写入，**在调用方（主线程）完成 `sanitized()`**，音频线程
    在下一个缓冲区读取已 sanitize 的设置并直接比较应用，避免音频线程重复分配。
  - 频谱采样按 `SPECTRUM_CHUNK_FRAMES = 2048` 的固定单声道 scratch 预混，整块提交给
    `SpectrumFeed.pushMonoBatch`，不在逐帧循环加锁。
  - `onConfigure` 初始化 `DspProcessor` 与 `SpectrumFeed`；`onFlush` 重置滤波器状态并清空频谱；
    `onReset` 释放引用。
- `Media3Backend` 持有单个 `DspAudioProcessor` 与 `SpectrumFeed`，实现 `setDsp(settings)`、
  `spectrumSnapshot()`、`clearSpectrum()`；`PlaybackEngine.setDsp` 转发到
  `PlaybackBackend.setDsp`（接口默认空实现，旧 JVM 测试替身无需改动），启动恢复的持久化 DSP
  在用户未手动调整前应用。
- `PlaybackController`：
  - `dsp: StateFlow<DspSettings>`、`lyricOffsets: StateFlow<Map<String, Long>>`、
    `spectrum: StateFlow<FloatArray>`（32 段）。
  - `setDsp(settings)`：同步更新 flow 与引擎，并通过 `PlaybackStorage` 将设置写入 `settings.json`
    （`applyDsp`）在串行 IO 线程异步持久化。
  - `setLyricOffset(trackId, offsetMs)`：clamp 到 ±10 s，0 删除条目，更新 flow 并经
    `PlaybackStorage.saveLyricOffsets` 写入 `lyric_offsets.json`（IO 线程，保留写入顺序）。
  - 频谱循环：由播放页生命周期驱动（`setSpectrumConsumerActive`），仅在**播放页可见/已恢复且正在
    播放**时每 ~33 ms 在后台 `Dispatchers.Default` 计算 `backend.spectrumSnapshot()` 并发布新
    `FloatArray`；暂停/停止或离开/后台时取消循环、发布全 0 并清空 ring buffer；服务销毁时取消任务、
    清空 ring buffer 并发布全 0。`spectrum` 的收集从应用根下移到 `PlayerScreen`，避免其它页面随
    30 fps 频谱帧重组。

## 3. 状态与数据流（`AppViewModel`）

- `AppUiState` 新增 `dsp`、`lyricOffsets`、`lyrics: LyricsUiState`；`AppViewModel` 暴露
  `spectrum: StateFlow<FloatArray>`。
- 当前曲目切换（`PlaybackSnapshot.current?.id` 变化）时自动加载歌词：
  1. `gateway.inspectTrack(trackId)` 读取数据层歌词（同名 `.lrc` 优先于内嵌歌词）；
  2. 曲目不存在或歌词为空/无时间标签 → `LyricsUiState.NoLyrics`；解析成功 →
     `LyricsUiState.Ready(trackId, lyrics, source)`；
  3. 真实读取失败（`inspectTrack` 抛出非取消异常，`AndroidLibraryGateway` 不再把异常吞成 `null`）→
     `LyricsUiState.Error(trackId)`，UI 显示重试按钮；无当前曲目 → `LyricsUiState.NoTrack`；
  4. 标签保存成功后的链路 `saveTags → TagSaveCoordinator.save → editTags → updatePlaybackMetadata →
     refreshLibrary → reloadLyrics(trackId)` 会对当前播放曲目**强制重新加载歌词**（覆盖
     Ready→Ready、Ready→NoLyrics、NoLyrics→Ready、Error→Ready）；加载结果仅在曲目仍是当前曲目时写回；
  5. 上述映射由纯逻辑 `LyricsStateResolver.kt` 的 `resolveLyricsUiState` / `loadLyricsUiState` 封装，
     可 JVM 单测。
- DSP 动作：`setEqEnabled`、`selectEqPreset`、`setEqBandGain`、`setLoudnessEnabled`、`resetDsp`
  （均基于 `controller.dsp.value` 当前值变换，避免连续拖动读旧值）。
- 歌词偏移动作：`setLyricOffset(trackId, ms)`、`adjustLyricOffset(trackId, deltaMs)`。

## 4. 页面与入口

### 4.1 播放页（`feature:player/PlayerScreen.kt`）

- 控制区新增两个入口按钮：**歌词**（`Icons.Rounded.Lyrics`）→ `player/lyrics`；**均衡音效**
  （`Icons.Rounded.Equalizer`）→ `equalizer`；48dp 最小触控高度，并显式设置本地化
  `semantics { contentDescription = … }`（与同排既有按钮一致）。
- 新增频谱卡片：32 根圆角竖条，底部对齐，按 `sqrt(能量)` 映射高度，空数据时仅显示轨道底色；
  带本地化 `contentDescription`（「音频频谱」）。频谱 `StateFlow` 仅在 `PlayerScreen` 内通过
  `collectAsStateWithLifecycle` 收集，并由页面生命周期（`LifecycleEventObserver`）上报可见性以
  启停频谱轮询。
- 宽屏（≥600dp）两栏与窄屏单栏布局均包含频谱与按钮。

### 4.2 沉浸歌词页（`feature:lyrics/ImmersiveLyricsScreen.kt`，路由 `player/lyrics`）

- 全屏页面，隐藏底部导航与 MiniPlayer；顶栏：返回、当前曲目标题 + 歌手（单行省略）。
- 歌词区：
  - 当前行使用 `TuneUnsealLyricTypography.lyricActive`（30sp Bold）与主文字色，相邻行（距离 = 1）
    68% 透明度，其余行 `onSurfaceVariant` 50% 透明度；居中对齐、宽屏内容最大宽度 840dp。
  - 自动滚动：当前行索引变化时 `animateScrollToItem` 居中（顶部预留约 34% 视口高度）。
  - 点击任意歌词行 seek 到 `lyricSeekTarget(line.timestampMs, offsetMs)`；当前行与非当前行
    垂直 padding 均为 12dp，行触控高度 ≥48dp。
- 偏移控制条：`−` / 当前值（带符号一位小数 + `s`） / `+`，步进 ±0.5 s，边界禁用；「重置」在
  非 0 时可用；一行说明显示来源（「内嵌歌词」/「同名 .lrc」）与范围 `-10.0 ~ +10.0 s`。
  偏移按曲目 ID 持久化，切换曲目自动读取对应值。
- 底部播放条（有当前曲目时显示）：`PlaybackSlider` + 上一首 / 播放暂停（56dp）/ 下一首。
- 状态：
  - 无当前曲目：空状态「暂无播放」+「返回」；
  - 加载中：`LoadingState`「正在加载歌词…」；
  - 无歌词：空状态「暂无歌词」+ 说明（无内嵌歌词或同名 `.lrc` 文件）；
  - 加载失败：`ErrorState` + 重试；
  - 切歌时先显示加载态，加载完成后自动刷新。
- 返回时恢复来源页面（播放页或设置页），不停止播放。

### 4.3 均衡音效页（`feature:equalizer/EqualizerScreen.kt`，路由 `equalizer`）

- 入口：播放页「均衡音效」按钮、设置页「声音 → 均衡与音效」行（`settings/equalizer`）。
- 顶部：返回、标题「均衡器」、动作「重置」（默认状态时禁用）。
- 实时提示横幅：「调整会立即作用于播放，并自动保存。」
- 声音分组：
  - 均衡器总开关（关闭时音频完全旁路）；
  - 响度均衡开关（平衡音量起伏并限制峰值到 -1 dBFS）。
- 预设：`FilterChip` 流式布局展示 7 个内置预设；当增益与内置预设都不一致时额外显示只读的
  「自定义」标记与说明（选中状态由 `eqPreset` 决定）。
- 10 段均衡：横向可滚动的一排 10 个竖向滑块（31 Hz – 16 kHz）：
  - 范围 `-12 .. +12 dB`，步进 0.5 dB（`steps = 47`），最低在底部、最高在顶部；
  - 每段上方为当前增益数值按钮（`+3.0 dB` / `0.0 dB`，等宽数字样式），点击打开数值输入对话框
    （校验 `-12.0..12.0`，非法输入禁用「应用」并显示错误提示），用于精确输入；
  - 下方为频点标签（31、62、125、250、500、1k、2k、4k、8k、16k Hz）；
  - 每段竖直滑块为自绘 Compose `Canvas` 控件（直接按实际 52dp × 164dp 测量，不再依赖旋转
    Material `Slider` 的父级约束）：触控区宽 52dp、高 164dp，上下各 12dp 留白，轨道长 140dp，
    滑块手柄半径 9dp 不被裁剪；`pointerInput` 按 y 坐标映射到 `-12..+12 dB` 并吸附 0.5 dB 网格；
  - 滑块语义：`contentDescription` 为「<频点> Hz 增益」，`stateDescription` 为当前 dB 值，
    并提供 `progressBarRangeInfo`（range `-12..+12`，`steps = 47`）、`setProgress` 动作与
    `focusable()`，支持 TalkBack/无障碍动作调节；数值按钮 `contentDescription` 为
    「编辑 <频点> Hz 增益，当前 <值> dB」；数值按钮最小高度 48dp；
  - 拖动时通过 `quantizeEqGain` 吸附到 0.5 dB 网格并立即回写 `PlaybackController`。
- 主题与响应式：使用 `MaterialTheme` 颜色（深浅色主题自动适配），内容最大宽度 840dp 并垂直滚动；
  底部预留导航栏 inset。

### 4.4 入口完整性

所有新增入口均有实际功能：播放页「歌词」打开沉浸歌词页、播放页「均衡音效」与设置页「均衡与音效」
打开均衡音效页（设置页该行显式设置 `contentDescription`）；页面内所有按钮（偏移 `±`/重置、
歌词行 seek、底部传输控制、预设、开关、重置、数值对话框应用/取消）均绑定真实动作；无占位按钮或
「敬请期待」项。

## 5. 持久化与兼容性

- `settings.json`：复用 M1 已有 `dsp` 字段（`eq_enabled`、`eq_preset`、`eq_gains_db`、
  `loudness_enabled`），由 `PlaybackController` 在调整后经串行 IO 执行器写回；
  旧版本/损坏字段继续按 M1 规则 sanitize 与 `.corrupt` 备份。
- `lyric_offsets.json`：复用 M1 已有 `Store.loadLyricOffsets()/saveLyricOffsets(map)`（clamp、
  丢弃 0、按 track id 排序）。`PlaybackStorageBackend` 新增的 `loadLyricOffsets()/saveLyricOffsets()`
  带默认实现（`emptyMap()`/`Unit`），生产实现委托 `Store`，旧测试替身无需修改。
- 歌词不在 M3 新增数据库：加载时通过现有 `LibraryGateway.inspectTrack` 读取已扫描/已编辑的
  内嵌歌词或同名 `.lrc`；标签编辑器（M1）对歌词的编辑会自然反映到后续加载。
- 权限清单不变：不新增 `RECORD_AUDIO`、存储或网络权限。

## 6. 可访问性与国际化

- 所有图标按钮与入口 48dp 触控目标，并提供本地化 `contentDescription`（返回、播放页歌词/均衡
  入口、设置页均衡入口、偏移减小/增大/重置、当前偏移值、编辑频点增益、滑块、播放控制、频谱）；
  偏移 `contentDescription` 使用 `formatLyricOffsetSeconds` 已带 `s` 后缀的文案，不重复单位；
  歌词行触控高度 ≥48dp；竖直滑块提供 `stateDescription`、`progressBarRangeInfo` 与 `setProgress`。
- 均衡器预设、开关、数值输入框均有可见文本标签；对话框输入错误有 `supportingText`。
- 新增文案全部写入 `core/designsystem/src/main/res/values/strings.xml` 与
  `values-zh-rCN/strings.xml`，`StringResourceParityTest` 校验键集与占位符一致。

## 7. 桌面 v0.6.1 对照与差异

| 能力 | 桌面 v0.6.1 | Android M3 |
| --- | --- | --- |
| 歌词解析 | LRC 时间标签、排序、当前行查找 | 同名算法与测试覆盖（多标签展开、小数补位、偏移查找） |
| 歌词偏移 | 按曲目持久化 ±10 s，步进 0.5 s | 相同范围/步进/持久化文件与 clamp 规则 |
| 沉浸歌词页 | 独立歌词窗口/全屏歌词、当前行高亮、点击跳转 | 全屏路由页面，自动居中、相邻弱化、点击行 seek、底部播放控制；**不新增锁屏歌词** |
| 均衡器 | 10 段 ±12 dB，`Q = 1.41`，7 预设 | 相同频点/增益/Q/预设；`custom` 自动识别；新增 0.5 dB 吸附与数值输入 |
| 响度均衡 | -12 dB 阈值、4:1、5 ms 攻击、100 ms 释放、-1 dBFS 限制 | 相同常量与压缩/限制行为 |
| 频谱 | FFT 2048 点、32 段、30–16 kHz、-60 dB 地板（`spectrum.rs` 未检出，低频频段映射无法核对） | 相同参数；改为 DSP 管线 PCM 采样（不依赖平台 `Visualizer`，无需录音权限）；bin 粒度映射下 44.1 kHz 第 0/2/4 频段、48 kHz 第 0/1/3 频段无 FFT bin，电平恒为 0（两种采样率均 29 段有 bin），作为待核对差异记录 |
| 音频引擎 | 桌面 DSP 管线 | Media3 `AudioProcessor` 链，默认设置位级直通；参数切换/拖动采用 10 ms 系数或 wet/dry 渐变并保留滤波器状态 |
| AIFF（D4） | 桌面支持 | 已决策（D4 选 A）：接受 Media3 不支持 AIFF，显示本地化错误卡、不崩溃，不引入 FFmpeg |

## 8. 测试与验证

JVM 单元测试（在 M1/M2 的 349 个基础上新增，当前共 417 个）：

- `core:model`：`LyricsTest`（11 个：解析、多时间标签、小数补位、排序、`activeLineAt`、偏移查找、
  强调级别、seek 目标、`lyricScrollTargetIndex` 滚动目标、偏移调整/clamp/格式化）、
  `DspLogicTest`（7 个：预设表、`withEq*`、custom 判定、reset、标签格式化）；`ModelTest` 覆盖
  `DspSettings.sanitized()` 按增益重算 preset（含不一致/未知预设）。
- `core:playback`：`DspTest`（18 个：RBJ peaking 双二阶系数与 +6/-6 dB 峰值/衰减响应、旁路位级
  直通、EQ 与响度对正弦波的影响、增益拖动保留状态且最大相邻样本差受限、EQ/响度开关渐变防跳变
  并恢复位级直通、快速切换下无非有限值、设置热更新）、`SpectrumTest`（12 个：FFT 单频峰值位置、
  频段映射、无 bin 频段（44.1 kHz 的 0/2/4）返回 null、静音、DB 地板）、`SpectrumFeedTest`（6 个：环形缓冲、
  批量推入与逐帧一致、快照、暂停清零、clear）。
- `app`：`DspAudioProcessorTest`（10 个：旁路位级直通且驱动频谱、EQ/响度改变 PCM、设置热更新、
  flush 清状态、float PCM 支持、不支持编码抛异常、空输入、16-bit 对称缩放与全范围 clamp、
  批量频谱仍有效）、`TagSaveCoordinatorTest`（2 个：保存后强制重载歌词、失败不触碰状态）、
  `LyricsStateResolverTest`（3 个：Ready/NoLyrics/读取失败→Error 重试态）、`PlaybackStorageTest`
  新增歌词偏移 IO 线程写入与顺序测试。
- 全量 `testDebugUnitTest`、`lintDebug`、`sbom`、`tools/generate_third_party_notices.py --check`、
  `tools/sensitive_scan.py` 与 `tools/test_sensitive_scan.py` 通过；隔离专用测试 AVD
  `tuneunseal_verify_api34` 复测并保存截图/UI XML/状态文件/像素分析输出作为验证附件
  （不复用日常模拟器）。

## 9. 已知限制

- 不提供锁屏歌词（按任务范围明确排除）；MediaSession 仍只展示标题/歌手/进度。
- 频谱来源是解码后经 DSP 的 PCM 采样（旁路与生效路径都会采样），不读取系统音频输出，
  因此无法反映其他应用的音频。
- 均衡与响度仅作用于 Media3 本地播放管线；后台/通知控制与前台服务沿用 M2 行为。
- 沉浸歌词页的自动滚动使用 `animateScrollToItem`，系统关闭动画（`ANIMATOR_DURATION_SCALE=0`）
  时由系统自动缩短为即时跳转。
- AIFF 仍按 D4 决策 A 处理：不支持播放并显示本地化错误卡。
