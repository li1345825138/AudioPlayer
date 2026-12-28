# 03: 给用户看的原因只在一处生成

**What to build:** 每一条播放失败提示里的原因都是用户看得懂的英文短句。系统给出的文字（可能是另一种语言）和程序内部的说法不再出现在提示里，只进诊断日志。已有的具体原因——格式不支持、文件被截短、找不到 MP3 音频、Layer I/II、自由格式、解码库加载不了、文件不存在、输出设备打不开——文字不变，不能因为这次改动变得更含糊。

现状是"把系统的读盘错误换成固定英文"分散在两个帧源里共五处，靠接口注释里的约定维持；流式播放引擎自己的三处原因没有走同一条路；没被转换的异常会原样漏给用户，取不到信息时还会显示异常的类名。改为只在播放会话取原因的那一处决定显示什么：

- 程序自己给出的、写给用户看的原因，原样显示；
- 否则是读盘类的错误，显示现在那句固定的"文件读不了"；
- 其余一律显示一句固定的、通用的英文说明；
- 后两种的原始信息由会话写进诊断日志。

规格见 `../spec.md` 的「三、给用户看的原因只在一处生成」。前一份规格的工单 12 引入了区分"我们自己的原因"与"系统错误"的那个类型，做法记在 `.scratch/mp3-playback/issues/12-wrap-up-verification.md` 的 `## Comments` 里。

并行提示：工单 07 会改 WAV 帧源的读取与跳转，工单 02、09 会改播放会话的其它部分，工单 08、09 会改流式播放引擎的播放循环。把改动限制在"原因从哪里来、怎么显示"上；后合并的一方先变基。

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

- [x] 播放会话取原因的那一处是唯一决定"给用户显示什么"的地方
- [x] 程序自己给出的原因原样出现在播放失败通知里；上面列出的各种具体原因文字与改动前逐字相同
- [x] 系统抛出的读盘类错误：通知里是固定的"文件读不了"那一句，系统原文不出现在通知里，但写进了诊断日志
- [x] 其它任何异常（包括没有信息的异常）：通知里是固定的通用说明，原始信息与异常类名都不出现在通知里，但写进了诊断日志
- [x] "取不到信息就显示类名"的规则已删除
- [x] 两个帧源与 MP3 帧索引里把系统错误换成固定英文的那几处转换已删除，帧源接口上相应的约定已删除
- [x] 流式播放引擎自己的原因（文件不存在、输出设备打不开、引擎已不可用）改用"写给用户看的原因"这同一种载体；那个类型的名字若因此不再贴切，改一个贴切的
- [x] 上述各条在播放会话的断言里用引擎替身断言；帧源套件里原先检查"固定英文"的断言相应调整为检查帧源现在实际抛出的东西，断言的数量不因此无故减少
- [x] 对新断言做变异检查：把"非自己的原因显示固定句"改成原样显示，确认断言变红，再改回
- [x] 全部断言套件通过

## Comments

### 2026-12-28 实施结果

分支 `hardening/03-user-facing-reason-in-one-place`。验收条件全部验证过。

**两句固定说明**（都在 `PlaybackSession` 里）

- 读盘类错误，文字没有变：`The file could not be read: the system reported an error`
- 其它没料到的错误，新写的：`The player ran into an unexpected error`

**类型的最终名字**：`UserFacingException`，由 `UnplayableTrackException` 改名，仍是 `IOException` 的子类（帧源与解码库的输入流只能抛 `IOException`）。它现在还要承载"输出设备打不开"，不再只是曲目播不了；真正把它与其它异常区分开的，是信息写给用户看。

**做法**

- `PlaybackSession.reasonOf` 是唯一决定显示什么的地方。`abandon` 改为收异常而不是文字，会话自己那句"音频输出不可用"也从同一条路走。
- 原文由会话原有的三行日志写下（"装载失败""出声失败""播放中途失败"），带异常类型与堆栈。原来的"系统报告的读写错误"那一行随转换一起消失。
- 帧源里的五处转换与 `from` 删除，系统的错误照原样抛出。
- `AudioEngine.play` 声明抛 `IOException`，"引擎已不可用"才能用同一种载体。

**各种原因的文字对照**

| 原因 | 改动前 | 改动后 |
| --- | --- | --- |
| 不是 WAV | `This is not a WAV file` | 相同 |
| WAV 格式不支持 | `WAV format 0x3 is not supported (only linear PCM is)` | 相同 |
| WAV 格式信息缺失 | `The WAV file is damaged: its audio format information is missing` | 相同 |
| WAV 格式信息无效 | `The WAV file is damaged: its audio format information is invalid` | 相同 |
| WAV 没有音频数据 | `The WAV file is damaged: it contains no audio data` | 相同 |
| 找不到 MP3 音频 | `No MP3 audio found in this file` | 相同 |
| Layer I / II | `MPEG Layer II audio is not supported (only Layer III is)` | 相同 |
| 自由格式 | `Free-format MP3 is not supported` | 相同 |
| 解码库加载不了 | `The MP3 decoder could not be loaded` | 相同 |
| 扩展名不认识 | `Unsupported audio file type: c.flac` | 相同 |
| 播放中被截短 | `The file could not be read to the end: it was cut short after it was opened` | 相同 |
| 文件不存在 | `The file is missing: <路径>` | 相同 |
| 输出设备打不开 | `The audio output device could not be opened for <音频格式>` | 相同 |
| 引擎已不可用 | `The audio output is no longer available` | 相同 |
| 引擎装载后不可用 | `The audio output is not available` | 相同 |
| 系统报告的读盘错误 | `The file could not be read: the system reported an error` | 相同 |
| 其它任何异常 | 异常信息原样；没有信息时是类名 | `The player ran into an unexpected error` |

**断言**

- 新套件 `PlaybackFailureReasonTest`，33 项。三类规则各在装载、出声、播到中途三个来处断言一遍；"文件不存在"与"输出设备打不开"用真实的 `StreamingEngine.open` 装载；日志一组另起 JVM。
- 先红后绿：读盘类 9 条、其它异常 9 条、引擎自己的原因 2 条、帧源抛出的类型 5 条，都先看到红。日志那一组写下时就是绿的，靠变异检查确认会变红。
- 帧源套件里检查固定英文的 5 条，改为检查抛出的是系统自己的异常类型。自己的原因那些断言，现在要求必须是 `UserFacingException`：用普通 `IOException` 抛会被会话换成"文件读不了"，变得更含糊。
- `Mp3FrameSourceTest` 从 244 减到 243：少的是"系统原文写进诊断日志"，这件事改由会话做，断言随之移到新套件（6 条）。其余现有套件数量不变，`PlaybackSessionTest` 没有改动。

**变异检查**：改坏 15 处，都让套件失败，在源码副本上做的。

| 改坏的地方 | 结果 |
| --- | --- |
| 非自己的原因改成原样显示 | 红 18 条 |
| 只有读盘类改成原样显示 / 其它异常退回类名 / 两种不分 | 各红 9 条 |
| 自己的原因也换成固定句 | 红 8 条 |
| 三处日志分别去掉 | 各红 2 条 |
| 文件不存在、设备打不开改用普通 `IOException` | 各红 1 条 |
| 帧源自己的原因改用普通 `IOException`（5 处） | MP3 帧源红 4 条、索引红 12 条，其余 3 处套件抛异常中止 |

**临时程序的验证**（没有进仓库，在本机 Windows 的 Java 27 上跑，真实会话、引擎与帧源，只把输出音频线换成代理对象）

- 给文件加区域锁造出真实的系统错误，WAV 与 MP3、装载时与播放中共四种：提示都是固定的那句，日志里有 `java.io.IOException: 另一个程序已锁定文件的一部分，进程无法访问。`。
- 播放中截短、去掉解码库、出声前引擎被关掉，以及六种打不开的文件：提示都是上表里那句，各通知一次，回到停止。
- 未在真实音频设备上验证。

**完整构建**：合入集成分支 `671766e` 之后 `mvn clean package` 通过。FrameSourceTest 15、Mp3FrameIndexTest 257、Mp3FrameSourceTest 243、MusicLibraryTest 30、PaintDifferentialTest 19、PlaybackFailureReasonTest 33、PlaybackModelTest 34、PlaybackSessionTest 147、SupersededLoadTest 29、WavFrameSourceTest 135，jar 自检 4 项，失败 0。真实 MP3 那一组实际运行了。没有碰界面代码，没有重新比对预览图。

合并时只有 `Mp3FrameSource.ensureDecoded` 一处冲突：保留工单 04 的结构，只换类型名。

**给其它工单**

- 工单 01、06："引擎已不可用"那句在仓库里还没有断言，因为构造引擎要有输出音频线。替身音频线到位后，断言关闭之后再 `play` 抛出 `UserFacingException` 即可补上。
- 工单 07：`WavFrameSource` 的读取与跳转里已经没有 `try`/`catch`，跳转失败直接抛系统的 `IOException`。`WavFrameSourceTest` 里"跳转不了"那条断言检查的就是它，改成只记位置时要一并改。
- 工单 08："输出设备失效"的原因用 `UserFacingException` 抛，否则只会显示通用的那句。其它异常照原样交给 `failed` 就行，不必转换。`FrameSource` 类注释里"播放线程只认这一种"那句没有动，收拢失败出口后由 08 改。
- 工单 09：`PlaybackFailureReasonTest` 里有三处引擎工厂（一个 lambda、两个 `StreamingEngine::open`），工厂去掉监听者时要跟着改。
- 引擎替身：`loadFailureNext`、`playFailureNext`、`setPlayFailure(String)`、`breakDown(String)` 里的文字现在代表程序自己写给用户看的原因；要伪造别的异常，用 `setPlayFailure(Throwable)` 与 `breakDown(Throwable)`。
- 工单 10：`PlaybackFailureReasonTest` 与 `Mp3FrameSourceTest` 各有一段"另起 JVM 并打开诊断日志"的代码，可以收成一份。
