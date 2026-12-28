# 10: 引入解码库并合并进 jar

**What to build:** 项目拥有它的第一个第三方依赖：MP3 解码库在构建时被取到项目内的本地仓库，并在打包时合并进最终的 `AudioPlayer.jar`。产物仍然是单个可双击运行的 jar，里面带着解码库的 class、它运行时要读的资源，以及它的许可证。把这个 jar 交给别人时符合 LGPL 的要求。

本单只做依赖与打包这条管道，不写 MP3 帧源（那是工单 11）。解码库为 `com.github.umjammer:jlayer:1.0.7`，经 JitPack，按标签版本号引用。工单 01 的结论里列出了解码时要从类路径读取的资源，合并时不能丢。详细决定见 `../spec.md` 的「第四步 · 依赖」。

**Blocked by:** 01, 03

**Status:** ready-for-agent

- [x] 构建描述文件声明这一个运行时依赖，并加入 JitPack 仓库地址；没有引入其它运行时依赖
- [x] 依赖被下载到项目内的本地仓库，用户目录的全局缓存里没有因此新增内容
- [x] 最终 jar 里包含解码库的 class 以及工单 01 列出的全部类路径资源，路径与库里一致
- [x] 有一条自动化检查证明：仅凭最终 jar 的内容，就能创建解码器并完成其查表资源的加载，不抛异常
- [x] 最终 jar 里仍然没有测试类与工具类，清单里的主类不变，播放器照常启动
- [x] LGPL-2.1 许可证全文在仓库里，并随产物进入 jar
- [x] README 增加第三方声明一节：库名、版本、许可证、源码地址
- [x] 新写一份 ADR，记录改用 Maven、本地仓库放在项目内、引入首个第三方依赖（经 JitPack 的 LGPL 库）这一组决定，包括考虑过的其它选项与各自被放弃的理由
- [x] 全部断言套件通过

## Comments

### 2026-12-28 实施结果

分支 `ticket/10-decoder-dependency`。验收条件全部验证过。环境：WSL2，OpenJDK 25.0.5.1，Maven 3.9.12，`DISPLAY=:0`。

**构建现在的步骤**（命令没有变，仍是 `mvn clean package`）

1. 跑断言套件。
2. maven-jar-plugin 打出 `target/AudioPlayer.jar`，不再直接写到项目根目录。
3. maven-shade-plugin 3.6.2 把解码库合并进去，就地替换这个 jar；合并前的那份留作 `target/original-AudioPlayer.jar`。
4. 自检 `check-jar`：单独起一个 JVM 运行 `src/test/java/PackagedJarCheck.java`，类路径上只有 `target/AudioPlayer.jar` 与 `target/test-classes`。它解一个 MPEG-1 双声道的静音 MP3 帧，断言采样率、声道数、样本数与全零。
5. `publish-jar` 把 jar 复制到项目根目录。自检失败就走不到这一步，根目录不会有 jar。

`-DskipTests` 与 `-Dmaven.test.skip=true` 会同时跳过第 1、4 步，仍打出合并好的 jar；两个开关都试过。

**自检确实会失败**

| 情形 | 结果 |
| --- | --- |
| 声明了依赖但没有合并（先写自检时的状态） | `NoClassDefFoundError: javazoom/jl/decoder/Bitstream`，构建失败 |
| 合并时故意去掉 `sfd.ser` | `unable to load resource 'sfd.ser'`，构建失败，根目录没有 jar |

**最终 jar 的内容**

- 解码库：`javazoom/` 下 77 个文件与库 jar 里的逐字节相同，其中四个资源都在原路径：`javazoom/jl/decoder/` 下的 `sfd.ser`、`l3reorder.ser`、`au2lin.ser`、`lin2au.ser`。包括 `converter`、`decoder`、`player`、`player/advanced` 四个包，没有裁剪；完整清单在本节末尾。
- 库自带的 `META-INF/services/javazoom.jl.player.AudioDeviceFactory` 与 `META-INF/maven/net.javazoom/jlayer/` 下的 `pom.xml`、`pom.properties` 也原样带上了。
- 库里有而最终 jar 里没有的条目只有 `module-info.class`；库的清单没有合并，清单是本项目自己的，`Main-Class: AudioPlayerGUI`。
- 许可证：`META-INF/licenses/jlayer-LGPL-2.1.txt`，与库源码仓库 1.0.7 标签的 `LICENSE.txt` 逐字节相同；另有 `jlayer-NOTICE.txt`。
- 其余都是本项目的生产 class，没有测试类与工具类，没有重复条目。
- 体积从 62579 字节变为 228069 字节（同一份生产代码，只差解码库与许可证文件）。

解码库的条目（class 省去扩展名）：

```
javazoom/jl/converter/
    Converter$PrintWriterProgressListener Converter$ProgressListener Converter RiffFile$RiffChunkHeader RiffFile WaveFile$Chunk WaveFile$ChunkData WaveFile$WaveFileSample WaveFile WaveFileOBuffer jlc$jlcArgs jlc
javazoom/jl/decoder/
    BitReserve Bitstream$1 Bitstream BitstreamErrors BitstreamException Control Crc16 Decoder$Params Decoder DecoderErrors DecoderException Equalizer$EQFunction Equalizer FileSource FrameDecoder GaplessTrim Header HuffCodeTab InputStreamSource JavaLayerError JavaLayerErrors JavaLayerException JavaLayerHook JavaLayerUtils LayerIDecoder$Subband LayerIDecoder$SubbandLayer1 LayerIDecoder$SubbandLayer1IntensityStereo LayerIDecoder$SubbandLayer1Stereo LayerIDecoder LayerIIDecoder$SubbandLayer2 LayerIIDecoder$SubbandLayer2IntensityStereo LayerIIDecoder$SubbandLayer2Stereo LayerIIDecoder LayerIIIDecoder$GrInfoS LayerIIIDecoder$III_SideInfo LayerIIIDecoder$SBI LayerIIIDecoder$SfTable LayerIIIDecoder$Temporaire LayerIIIDecoder$Temporaire2 LayerIIIDecoder Manager OBuffer OutputChannels SampleBuffer Source SynthesisFilter au2lin.ser l3reorder.ser lin2au.ser sfd.ser
javazoom/jl/player/
    AudioDevice AudioDeviceBase AudioDeviceFactory FactoryRegistry JavaSoundAudioDevice JavaSoundAudioDeviceFactory NullAudioDevice NullAudioDeviceFactory Player jlp
javazoom/jl/player/advanced/
    AdvancedPlayer PlaybackEvent PlaybackListener jlap$InfoListener jlap
META-INF/services/javazoom.jl.player.AudioDeviceFactory
META-INF/maven/net.javazoom/jlayer/pom.xml
META-INF/maven/net.javazoom/jlayer/pom.properties
```

**其它验证**

- 合入集成分支（含工单 05、08）之后完整重建，断言套件 7 个全部通过：FrameSourceTest 15、Mp3FrameIndexTest 257、MusicLibraryTest 30、PaintDifferentialTest 19、PlaybackModelTest 34、PlaybackSessionTest 101、WavFrameSourceTest 118。此时 jar 为 236351 字节，比上面多出的部分来自那两张工单的 class。
- 不带 `clean` 再构建一次也正常，没有重复合并。
- 解码库下载到 `.m2/repository/com/github/umjammer/jlayer/1.0.7/`，SHA-256 与工单 01 实测的那份相同。首次构建前与历次构建后比对 `~/.m2` 全部文件的路径、大小、修改时间，没有差异。
- 把 jar 单独复制到空目录启动，10 秒内没有退出或报错，并创建了 `songs/`。没有验证出声（本机没有音频设备）。

**比工单多做的一点**

- jar 里除了许可证全文，还放了一份几行字的使用声明 `jlayer-NOTICE.txt`。LGPL 第 6 条要求每一份程序都写明用了这个库，而 README 不随 jar 走，只拿到 jar 的人看不到它。

**留给别的工单**

- 工单 11：测试类路径自动带上了解码库，直接用即可。
- 工单 12：README 的「Skip the assertions」一条可以补一句，`-DskipTests` 也会跳过 jar 自检。
- 需要维护者决定：仓库里没有本项目自己的许可证文件。LGPL 第 6 条要求分发条款允许接收者为自用而修改程序、并为调试这种修改做逆向工程；公开分发 jar 之前最好写明本项目的许可证。
