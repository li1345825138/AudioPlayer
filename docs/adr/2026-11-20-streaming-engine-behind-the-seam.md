# 生产引擎改成流式播放，Clip 整段预加载的实现删除

接缝上的第一个生产适配器 `ClipEngine` 把整首 WAV 解成 PCM 一次性放进堆：`Clip.open()` 的耗时与内存都跟曲目长度成正比——本机 `songs/` 里那首 32 分钟 / 320MB 的 wav，装载要数秒，堆上限直接决定"能不能开播"，停止之后那份 PCM 还留在缓存槽位里占着几百 MB。这不是可接受的代价，而 `Clip` 也没有任何办法避免它。

我们决定把生产适配器换成**流式实现** `StreamingEngine` + `WavFrameSource`：`WavFrameSource` 自己解析 WAV（RIFF）头、按帧顺序读 PCM，`SourceDataLine` 写满即阻塞形成天然背压，读缓冲约一秒音频。常驻内存与曲目总长无关，装载只解析几十字节的头。

`PlaybackSession`、`AudioEngine`（7 个方法）、`AudioEngineFactory`、面板与测试一行不改：换的是接缝下面那一个适配器，这正是 `docs/adr/2026-10-14-playback-session-seam.md` 当初留出接缝的理由。

**Considered Options**：

- 保留 `ClipEngine` 作为可选实现、加开关回退（出问题能切回去，代价是两套状态机与两套验收协议长期并存，而其中一套已经明显不可用）——**否决**；
- 非 PCM 格式（IEEE float、ADPCM 等）用 `AudioSystem.getAudioInputStream(Encoding, ...)` 转换兜底（兼容面更广，代价是 seek 要重开流转跳、缓冲管线多一层、转换行为随 JVM 实现而异）——**否决**，曲库现状全是线性 PCM；
- 固定字节数读缓冲（实现更少，但高采样率下不足一秒、低采样率下白占内存）——**否决**，按帧率算只多两行。

**Consequences**：

- **内存与装载**：从"整段 PCM"降到约一秒读缓冲；装载从数秒降到毫秒级。`docs/adr/2026-10-14-single-slot-audio-reuse.md` 那条"同曲复用已解码音频"的决策因此**失去前提**——不再有解码可省。缓存槽位本身保留（同一首停止后再播只回零、不重开音频线），但它不再是为了省几百 MB。
- **`ClipEngine` 与旧 `AudioStreamRunnable` 删除**，不留回退开关。接缝依然有两个适配器：`StreamingEngine`（生产）与 `FakeEngine`（测试），所以"只有一个实现时接口只是猜想"这条立论没有被破坏。
- **只支持线性 PCM**（8bit 无符号 / 16+bit 有符号 / EXTENSIBLE 包装的 PCM 子格式）。其余格式在 `WavFrameSource.open` 被拒，走既有的装载失败路径（`System.exit(-1)`，本轮不改这个行为）。
- **线程模型从"引擎自带播放线程"变成"引擎自持一根播放线程"**：`play()` 起线程并立刻返回（会话的命令线程不能被一部 32 分钟的曲目占住），`pause()` / `seek()` / `rewind()` / `close()` 先让那根线程退出再动音频线。写线在锁外进行，所以暂停与跳转不必等一秒的缓冲写完，只需等当前这一次 `write` 返回。
- **Repeat 不再是 mixer 级 `Clip.LOOP_CONTINUOUSLY`**，而是播放循环读到 data 末尾时回跳第 0 帧。进度靠"线的累计帧数取余"回零，与旧实现同一套取余语义。
- **seek 必须 flush**：直接改帧源游标会让已经写进音频线缓冲的旧位置音频继续响最多一秒。跳转一律"停线 → 等播放线程退出 → flush → 改帧源 → 重设位置偏移 → 需要时重启"，与 `Clip.setMicrosecondPosition` 的效果对齐。
- **进度按"已渲染帧数"算，不按读帧游标**：游标领先听感约一个缓冲；`SourceDataLine.getLongFramePosition()` 量的是真正播出去的帧，配合"跳转时重设的偏移"就能在 seek 后立刻正确归零/跳位。
- **播放路径本机仍验不了**（WSL 无音频设备，`AudioSystem.getMixerInfo()` 返回 0 个 mixer）。线上协议与上一版相同：编译 + headless 断言（新增 `WavFrameSourceTest` 118 项）+ Windows 宿主按 `docs/verification/2026-11-20-streaming-engine.md` 验收。
- **引擎自身的并发没有自动化断言**：读帧写线的播放线程何时起、何时退、flush 的时机，本机开不了音频线就测不到。造一个假的 `SourceDataLine` 可以测（代价是再接缝一次，把 `Line` 也变成可注入），本轮不做；这几条只能靠上面的验收清单。

**2026-12-27 更新**：上文"其余格式走既有的装载失败路径（`System.exit(-1)`，本轮不改这个行为）"已不再成立。`StreamingEngine` 不再退出进程：

- 装载失败（非线性 PCM、坏文件、文件不在了、音频线打不开）抛出带原因的 `IOException`，由播放会话报成播放失败，面板弹提示后回到停止。音频线打不开时原因写明是输出设备的问题，底层异常另记诊断日志。
- 关闭失败只写诊断日志。因为进程会继续跑，音频线关不掉时仍会接着关曲目文件，免得漏掉句柄。
- 对已关闭或已失败的引擎调用 `play()` 改为抛异常，与 `AudioEngine` 上写的约定一致。原先是悄悄返回，会话会以为已经在播。

**2026-12-28 更新**：引擎现在从帧源取 PCM，不再直接认识 WAV（见 `2026-12-27-frame-source-seam.md`）。上文有三处说法因此只对 WAV 成立：

- "常驻内存与曲目总长无关"：MP3 曲目另有一份 MP3 帧索引，每分钟音频约 20 KB，随长度增长。整首仍然不会解码进内存。
- "装载只解析几十字节的头"：MP3 要把整个文件的 MP3 帧头扫一遍，耗时与文件大小成正比，几 MB 的文件仍是毫秒级。
- "只支持线性 PCM"说的是 WAV 文件。MP3 由它自己的帧源解码成 16 位线性 PCM 再交给引擎。
