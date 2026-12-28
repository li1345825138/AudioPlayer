# 07: 抽出帧源接口

**What to build:** 流式播放引擎不再直接认识 WAV，而是只依赖「帧源」这个接口；现有的 WAV 帧源成为它的第一个实现。WAV 曲目的播放、暂停、跳转、Repeat、进度表现完全不变。做完之后，再加一种格式只需要再写一个帧源，引擎里的播放线程与时序逻辑不用复制。

这是为 MP3 做的预备重构，本身不涉及 MP3。详细决定见 `../spec.md` 的「第三步」。

并行提示：本单会改流式播放引擎，工单 05、06 同时在改它的失败处理部分；后合并的一方先变基。

**Blocked by:** 03

**Status:** ready-for-agent

- [x] 有一个帧源接口，能力为：音频格式、总帧数、当前读取位置、按帧跳转（越界钳制）、顺序读取整帧的 PCM 并在末尾给出明确信号、关闭
- [x] 帧与毫秒的换算、总时长由接口基于格式与总帧数统一提供，不需要每个帧源各写一份
- [x] 现有的 WAV 帧源实现该接口，对外行为不变
- [x] 流式播放引擎只依赖帧源接口，不再引用 WAV 帧源的具体类型
- [x] 引擎装载时按文件扩展名（不区分大小写）选择帧源，选择逻辑只有一处；目前只登记了 WAV，其它扩展名按装载失败处理并带有可读的原因
- [x] `AudioEngine` 接缝、播放会话、面板没有改动
- [x] 输出音频线没有被做成可注入的
- [x] 现有的 WAV 帧源断言套件一行不改，全部通过；其余套件全部通过
- [x] 新写一份 ADR，记录接缝下放到帧源的决定，并说明 2026-10-14 那份 ADR 曾否决"接缝下放到帧源 + 输出线"、现在为什么只取帧源这一半

## Comments

### 2026-12-27 实施结果

分支 `ticket/07-frame-source-interface`。验收条件全部满足。ADR 是 `docs/adr/2026-12-27-frame-source-seam.md`。

**帧源接口 `FrameSource`**（`src/main/java/FrameSource.java`，工单 11 据此实现）

| 方法 | 语义 |
| --- | --- |
| `AudioFormat format()` | 读出的 PCM 的格式 |
| `long frameCount()` | 总帧数 |
| `long positionFrame()` | 下一次读取从哪一帧开始，从 0 起 |
| `void seekFrame(long)` | 挪到指定帧，越界钳制到 [0, 总帧数]；之后读到的内容与从头顺序读到该帧时相同 |
| `int read(byte[], int offset, int length)` | 没到末尾时至少读出一帧，只读出整帧，可以少于 `length`；已在末尾时返回 -1。`length` 不是帧大小的整数倍、或容不下一帧时抛 `IllegalArgumentException` |
| `void close()` | 继承自 `Closeable` |
| `durationMs()` / `msForFrame(long)` / `frameForMs(long)` | 接口已提供，不用实现 |

实现时还要守的约定（接口的类注释里也有）：

- 打开即完成装载，读取位置在第 0 帧。装不了就抛带可读原因的 `IOException`，并关掉已经打开的文件。
- `format()` 与 `frameCount()` 打开之后不变，关闭之后仍可读：引擎的进度读数在锁外取它们，可能撞上关闭。
- 其余方法不用加锁。
- 从头读到末尾，读出的总帧数必须恰好等于 `frameCount()`。
- 读盘失败抛 `IOException`。其它异常不能漏出 `read` 与 `seekFrame`：播放线程只捕获 `IOException`，漏出去的运行时异常会让它无声无息地结束。解码库会抛运行时异常，要在帧源里接住。

**登记新帧源**：在 `FrameSource.open(File)` 的 `switch` 里加一行，例如 `case ".mp3" -> Mp3FrameSource.open(file);`，扩展名写小写。引擎不用改。`FrameSourceTest` 用 `.flac` 代表未登记的扩展名，登记 `.mp3` 不会碰到它。

**验证**

- `mvn clean package` 全部通过，合入集成分支之后又跑过一遍。`WavFrameSourceTest` 没有改动，118 项全过；`FrameSourceTest` 是新增的，15 项；其余套件的断言数与之前相同。
- 变异检查：分别改成区分大小写、未登记的扩展名按 WAV 打开、取第一个点作扩展名、毫秒换算不钳制末尾，`FrameSourceTest` 每次都变红。
- 用临时程序直接调用 `StreamingEngine.open`：`.flac` 走到现有的装载失败路径，日志里带着原因；`.WAV` 通过了帧源这一步，停在本机没有音频设备。
- 播放、暂停、跳转、Repeat 的实际出声没有验证（本机没有音频设备）。引擎里只换了帧源的类型与打开方式，时序代码没有动，留给 Windows 验收。

**留给别的工单**

- **工单 05**：未登记扩展名的原因写成了英文 `Unsupported audio file type: <文件名>`，因为播放失败提示用英文。`WavFrameSource` 现有的原因全是中文，直接放进英文对话框会中英混排。本单要求 WAV 行为不变，没有改。
- **工单 11**：`StreamingEngine.open` 与 `AudioEngineFactory` 的注释写着装载时"只解析头部""只解析 WAV 头"，加入 MP3 之后不再准确。前者本单没改，免得与工单 05 冲突；后者属于本单不能动的接缝。
