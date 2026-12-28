# 01: 解码库验证（原型）

**What to build:** 在 JDK 25 上实测选定的 MP3 解码库 `com.github.umjammer:jlayer:1.0.7`（经 JitPack）确实能把 `songs/` 里那首 MP3 解成 PCM，并把后续工单要依赖的事实记录下来。这是一次性原型，用来在写生产代码之前排除"库根本不能用"的风险；它不产出任何生产代码，也不改构建。

规格见 `../spec.md`。原型代码与脚本放在 `.scratch/mp3-playback/prototype/` 下。下载的库放在项目内一个不入库的目录里，不写入用户目录的全局缓存。结论写在本文件末尾的 `## Comments` 下。

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

- [x] 在 JDK 25 上用该库把 `songs/` 里那首 MP3 从头解到尾，不抛异常，解出的 PCM 不是静音；记录 MP3 帧数、每个 MP3 帧解出的帧数、采样率、声道数
- [x] 记录逐个 MP3 帧解码、以及"只跳过不解码"两种用法的确切类名与方法名
- [x] 记录解出的 PCM 的样本类型、字节序与声道交错顺序
- [x] 列出库里解码时要从类路径读取的资源文件，供合并 jar 的工单使用
- [x] 手工拼出的静音 Layer III MP3 帧（MPEG-1 与 MPEG-2 各一种）能被解成数量正确的全零帧；做不到则记录原因与可行的替代做法
- [x] 把一个 MP3 帧的主数据破坏后解码，记录库的表现（抛什么异常，或返回什么）
- [x] 确认文件开头的 Xing/Info 帧是否会被库当成普通 MP3 帧解出
- [x] 从某个中间位置之前 k 个 MP3 帧处用全新的解码状态开始解，与顺序解码到同一位置的结果比较，找出逐样本一致所需的最小 k；若始终有差异则记录差异幅度
- [x] `songs/` 里没有那首 MP3，或者库解不了它：停下来报告，不自行换库
- [x] 没有改动任何生产代码、测试代码与构建文件

## Comments

2026-12-27，工单 01 实测。环境：OpenJDK 25.0.5.1（WSL）、`jlayer-1.0.7.jar`（sha256 `01aa0e79…66ec540`）、`songs/月乃 - 穿花蛱蝶兰间舞.mp3`。复跑：先把那首 MP3 复制到 worktree 的 `songs/`，再 `bash .scratch/mp3-playback/prototype/run.sh`（约 1.5 分钟；下载物与样本在 `target/decoder-spike/`，不入库）。下面没有特别注明的都是实测；注明「读源码」的没有跑过。

**结论：这个库在 JDK 25 上能用。** 真实曲目从头解到尾零异常，与 ffmpeg 解同一文件逐样本对照，最大相差 1.56（16 位刻度，扣除 0.2% 的固定增益差与削顶样本）。工单 10、11 可以照原计划用它。

### 与 notes.md 调研结论不一致的地方

| notes.md 的说法 | 实测 |
| --- | --- |
| 那首 MP3 是 64 kbps | 音频 MP3 帧全是 128 kbps。64 kbps 是开头那个 Info 帧自己的码率（192 字节，音频 MP3 帧是 384 字节）。元数据帧的码率不能当成文件的码率 |
| Xing/Info 帧会被当成普通 MP3 帧解出来 | 位于流的开头时，`readFrame()` 会自动跳过 Xing 与 Info。VBRI 不会被跳过；`seek(0)` 之后 Info 也不会被跳过（见下） |
| 库不提供跳转 | 1.0.7 有 `Bitstream.seek(long)`、`FileSource` 与 `Decoder.seekNotify()`，可用 |
| 时长估算不认 Info，不读 LAME 的延迟与填充 | 认 Info，也有 `Header.encoderDelay()` / `encoderPadding()`（读源码）。本规格用不到 |
| 位读取越界，抛数组下标 433 越界 | 比特流读取已有边界保护（读源码）。损坏时实测抛的是另外两种异常，见「损坏」 |
| 提前约 10 个 MP3 帧是保守值 | 对 MPEG-1 够用；对低码率的 MPEG-2 不够，实测最多要 81 个，见「跳转提前量」 |

### 真实曲目的数字

- 文件 3731237 字节，ID3v2 占 101 字节，Info 帧在偏移 101，第一个音频 MP3 帧在偏移 293，没有尾部标签。
- 音频 MP3 帧 9716 个（与 Info 帧里登记的个数一致），每个解出 1152 帧（2304 个 `short`），共 11192832 帧，48000 Hz、2 声道，233.184 秒。
- 不是静音：峰值 32767，RMS 11034。开头几个 MP3 帧本身是全零，断言"不是静音"或"跳转后一致"时不要只看开头。
- 全曲解码约 0.9 秒。

### 用法（类都在 `javazoom.jl.decoder` 包）

```java
Bitstream stream = new Bitstream(inputStream);
Decoder decoder = new Decoder();

Header h = stream.readFrame();            // null 表示读完
try {
    SampleBuffer b = (SampleBuffer) decoder.decodeFrame(h, stream);
    // b.getBuffer()[0 .. b.getBufferLength())
} finally {
    stream.closeFrame();                  // 每个 MP3 帧都要关，抛异常时也要
}
```

- 只跳过不解码：`stream.readFrame(); stream.closeFrame();`。跳过之后再解，要按「跳转提前量」重新预热。
- 当前 MP3 帧在流里的偏移：`readFrame()` 之后 `stream.position() - h.framesize - 4`。`h.framesize` 不含 4 字节帧头。
- `h.version()`（`Header.MPEG1` / `MPEG2_LSF` / `MPEG25_LSF`）、`h.layer()`、`h.frequency()`、`h.mode()`（`Header.SINGLE_CHANNEL` 为单声道）；`b.getChannelCount()`、`b.getSampleFrequency()`。
- `Header` 与 `SampleBuffer` 每次都是同一个对象，内容会被下一次覆盖，要留就复制。

陷阱：

- **不要用 `Decoder.decodeNextFrame` / `decodeNextFrameToPCM`。** 第 2 次调用就抛 `ArrayIndexOutOfBoundsException`（库的缺陷：解码器一直写第一次的缓冲）。
- **一个 `Decoder` 只能配一个 `Bitstream`。** 中途换成另一个 `Bitstream` 不报错，但解出来是错的。所以不能"每个 MP3 帧各建一个 Bitstream"。
- **不要把整个文件直接交给 `Bitstream`。** 它要求下一个 MP3 帧紧跟在后面，否则连当前这个也丢：末尾有 ID3v1 时丢最后一个；中间夹垃圾时丢垃圾前的一个；某个 MP3 帧的采样率或单双声道不同，或帧头损坏时，它和它前面那个都丢。总帧数会因此对不上索引。
- **建议的做法：** 给 `Bitstream` 一个只交出索引里 MP3 帧的 `InputStream`（首尾相接，不含标签、垃圾、元数据帧和格式不符的 MP3 帧）。实测真实曲目这样喂与直接喂文件逐样本一致；上述各种情况下，交出的个数都与索引里同格式的个数相等。

### PCM

- `short[]`，16 位有符号；是 Java 的 `short`，没有字节序，写成小端字节由帧源负责。
- 声道交错，左在前：只有左声道有声的样本，偶数下标峰值 15545，奇数下标为 0。单声道连续存放。
- `getBufferLength()` 是 `short` 的个数（帧数 × 声道数），不是帧数。
- 满刻度取 32700 而不是 32768，比 ffmpeg 轻 0.2%，听不出来。

### 类路径资源（给工单 10）

- 解码时唯一会读的资源：`javazoom/jl/decoder/sfd.ser`。拿掉它，第一次 `decodeFrame` 抛 `ExceptionInInitializerError`（是 `Error`，cause 为 `IOException: unable to load resource 'sfd.ser'`）。
- jar 里同目录还有 `l3reorder.ser`、`au2lin.ser`、`lin2au.ser`，逐个拿掉都不影响 Layer III 解码；整包合并时会自然带上。
- **`new Decoder()` 不会读资源**，第一次 `decodeFrame` 才读。"仅凭最终 jar 能完成查表加载"的检查必须真的解一个 MP3 帧，用下面的静音 MP3 帧即可。
- jar 根目录有一个 `module-info.class`，合并时应排除；另有 `META-INF/services/javazoom.jl.player.AudioDeviceFactory`，属于库自带的播放器，解码用不到。

### 合成的静音 MP3 帧

帧头 4 字节，其余全零，都能解成数量正确的全零帧；只有 1 个或连续 10 个都可以。

| 帧头 | 格式 | 长度 | 每个解出 |
| --- | --- | --- | --- |
| `FF FB 90 00` / `FF FB 90 C0` | MPEG-1，44100 Hz，128 kbps，双 / 单声道 | 417 字节 | 1152 帧 |
| `FF F3 80 00` / `FF F3 80 C0` | MPEG-2，22050 Hz，64 kbps，双 / 单声道 | 208 字节 | 576 帧 |
| `FF E3 80 00` / `FF E3 80 C0` | MPEG-2.5，11025 Hz，64 kbps，双 / 单声道 | 417 字节 | 576 帧 |

### 损坏

真实曲目与一个 MPEG-2 样本，每种破坏方式各 3000 次：

- **只破坏主数据：从不抛异常，照样返回满额样本，内容是杂音，峰值可到满刻度。** 比特储备会把影响带到后面，共 3–5 个 MP3 帧不对。
- **破坏边信息：三种结果都有。** 抛 `ArrayIndexOutOfBoundsException`（`huffman_decode`，下标 580）；抛 `ArithmeticException`（除以零，只在 MPEG-2 上见到）；或返回 0 个 `short`。都是运行时异常，没有见到 `DecoderException`。
- 抛异常后缓冲里可能留有半截样本，应整个丢弃。同一个 `Decoder` 可以接着用，最多 11 个 MP3 帧之后恢复到与未损坏时逐样本一致。
- JIT 会省掉热点异常的 message 与栈，写诊断日志时要自己带上 MP3 帧序号与异常类名。

对工单 11 的影响：规格里的坏帧判据（抛异常，或数量不对）**识别不出主数据损坏**，这种情况会听到短促的杂音而不是静音；帧数仍然正确。是否要补救由协调者决定。

要在断言里稳定触发坏帧，应改边信息而不是主数据（下标从 MP3 帧起点算，基于上表的双声道静音 MP3 帧）：

- 抛异常：MPEG-1 令 `[8]=FF, [9]=80`；MPEG-2 令 `[6]=03, [7]=FE`。
- 返回 0 个 `short`：作为第一个 MP3 帧，MPEG-1 令 `[4]=FF, [5]=80`；MPEG-2 令 `[4]=FF`。

**读盘失败与坏帧能分开：** 底层 `InputStream` 抛 `IOException` 时，由 `readFrame()`（不是 `decodeFrame`）抛出 `BitstreamException`，`getErrorCode()` 为 `Bitstream.STREAM_ERROR`（258），原异常在 `getException()`，**`getCause()` 是 null**。`Bitstream` 会预读（缓冲 8192 字节），所以失败会比出错位置早一点冒出来。

### 开头的元数据帧

- 流的第一个 MP3 帧带 Xing 或 Info 标记时，`readFrame()` 自动跳过，不解出。
- **VBRI 不会被跳过，会被解成一个普通 MP3 帧**（库的缺陷：标记应在 MP3 帧起点后 36 字节处，它去 40 处找）。
- `Bitstream.seek(0)` 之后，Info 帧会被当成普通 MP3 帧交出来，后面的内容全部错后一个；seek 到第一个音频 MP3 帧则与首次读取逐样本一致。
- 所以排除元数据帧要靠工单 08 的索引，不能指望库。按上面「建议的做法」喂，这三条都碰不到。

### 跳转提前量

做法：从目标之前 k 个 MP3 帧处，用全新的 `Bitstream` 与 `Decoder` 起解，与顺序解码逐样本比较。真实曲目测了 9616 个位置，另外 14 个由 LAME 编码的样本各测 180–736 个位置。**k 够大之后全部逐样本一致，不需要容差。**

| 样本 | 所需最小 k |
| --- | --- |
| 真实曲目（MPEG-1，128 kbps） | 3 |
| MPEG-1，320 / 128 / 64 kbps，以及可变码率 | 2 / 3 / 5 / 3 |
| MPEG-1，32 kbps，单 / 双声道 | 8 / 9 |
| MPEG-2 / 2.5，16–64 kbps | 4–5 |
| MPEG-2.5，8 kbps，8 kHz 单声道 | 7 |
| MPEG-2，8 kbps，16 kHz 双声道 / 24 kHz 单声道 | 19 / 24 |
| MPEG-2，8 kbps，24 kHz 双声道 | 81 |

k 差一点的后果不轻：解得出声音，但与正确值最多差四万多（满刻度量级），会是一声爆音。

**建议不要用固定的 10，按字节数往前退：**

1. 先退 1 个 MP3 帧（MPEG-1）或 2 个（MPEG-2 / 2.5）。
2. 再继续往前退，直到第 2 步退过的那些 MP3 帧的主数据槽合计不少于 511 字节（MPEG-1）或 255 字节（MPEG-2 / 2.5），或到了第一个音频 MP3 帧为止。
3. 主数据槽 = MP3 帧长度 − 4 − 边信息（MPEG-1 双 / 单声道 32 / 17 字节，MPEG-2 / 2.5 为 17 / 9 字节）− 有 CRC 时再减 2。

这条规则在全部 15 个文件的每个测试位置上都逐样本一致；它按最坏情况算，会比实际所需多退几个。库文档里的说法（丢掉第一个有样本的 MP3 帧，从下一个开始用）对 MPEG-2 / 2.5 不成立，不要照抄。

- 预热途中，数据不足的 MP3 帧返回 0 个 `short`，不抛异常；这不是坏帧，不要写日志。
- 一次跳转（新建两个对象，解 11 个 MP3 帧）约 0.8 毫秒，没有必要为省开销而复用解码器。复用同一对对象，改用 `Bitstream.seek` + `Decoder.seekNotify()`，结果同样一致。

### 没有覆盖的

- 听感没有验证（本机没有音频设备），留给 Windows 验收。
- 只有一首真实 MP3；其余样本都由 LAME 编码，没有测带 CRC 的真实文件和其它编码器的输出。
- 库的静态查表是首次使用时才建的，没有加锁（读源码）。若第一次解码可能同时发生在两个线程上，要自己避免。
