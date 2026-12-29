# AudioPlayer

A desktop player for local audio files (WAV and MP3). The user picks a file from a list on the left and drives playback from a control panel on the right. This document fixes the words we use for that model; it is a glossary, not a spec.

## Language

### 曲库与曲目

**曲目 (Track)**:
`songs/` 目录下一个受支持的音频文件（WAV 或 MP3）在列表中的条目，以完整文件名（含扩展名）标识。`a.wav` 与 `a.mp3` 是两条不同的曲目。
_Avoid_: 歌曲、音乐、Song、Music

**曲目名 (Track Name)**:
曲目在列表中显示的名字：文件名去掉扩展名。只有两条曲目去掉扩展名后重名时，这几条才连扩展名一起显示。曲目名只用于显示，不用于标识曲目。
_Avoid_: 歌名、标题、Title

**曲库 (Library)**:
当前 `songs/` 目录下全部曲目构成的有序集合，即左侧列表展示的内容。
_Avoid_: 播放列表、Playlist、列表

**选中曲目 (Selected Track)**:
曲库中被高亮、作为播放与切歌目标的曲目。选中不等于正在播放——选中只决定"对谁操作"。
_Avoid_: 当前歌曲、Current、焦点

### 播放

**播放会话 (Playback Session)**:
从用户按下播放（或在播放中切歌）开始，到被停止、被切歌取代或曲目播完为止的一段过程。播放状态、播放位置与 Repeat 都属于某一个播放会话。
_Avoid_: 播放线程、播放任务、播放器、Player

**播放引擎 (Playback Engine)**:
播放会话之下真正把曲目文件变成声音的模块，坐在 `AudioEngine` 这道接缝后面：负责出声、暂停、回零、跳转、循环与进度读数。界面与播放会话只依赖它的行为，不关心它接的是哪种音频设施。
_Avoid_: 音频线程、AudioStreamRunnable、Clip

**流式播放 (Streaming Playback)**:
本项目唯一的播放引擎实现：从帧源按顺序取 PCM 音频、写进输出音频线，写满即阻塞自然限速。不论曲目是哪种格式、有多长，都不会把整首解码进内存。
_Avoid_: 预加载、整段解码、Clip

**帧源 (Frame Source)**:
流式播放之下把一种文件格式变成 PCM 音频的那一层：能按顺序读、能跳到任意位置、知道总长度。每种受支持的格式（WAV、MP3）各有一个帧源，播放引擎不关心手上是哪一个。
_Avoid_: 解码器、Decoder、Reader

**帧 (Frame)**:
PCM 音频的一个采样帧：同一时刻每个声道各一个采样。播放位置、总长度与跳转都以帧计。不加修饰的「帧」一律是这个意思。
_Avoid_: 采样、Sample

**MP3 帧 (MP3 Frame)**:
MP3 文件里的一个压缩单位，解码后得到固定数量的帧。它不是帧——提到它时必须带上「MP3」。
_Avoid_: 帧（单独使用）、压缩帧、数据帧

**播放失败 (Playback Failure)**:
播放会话既不是因为用户操作、也不是因为曲目播完而结束：没能开始出声，或播到中途无法继续。播放失败只结束这一次播放会话——提示用户原因并回到停止，曲目仍留在曲库并保持选中；程序不会因此退出。
_Avoid_: 崩溃、出错、异常退出

**装载失败 (Load Failure)**:
播放失败的一种原因：曲目没能进入可播放状态——文件损坏、格式不受支持，或音频设备打不开。
_Avoid_: 加载错误

**播放状态 (Playback State)**:
播放器当前所处的三种状态之一：Stopped / Playing / Paused。它是唯一的播放状态真相。
_Avoid_: isPause 标志、布尔播放标志

**播放 (Playing)**:
音频流正在输出声音的状态。

**暂停 (Pause)**:
音频流停止输出但保留播放位置的暂态，可以就地继续播放。

**停止 (Stop)**:
终止播放并把播放位置归零，只能重新开始。停止不是暂停——暂停保留播放位置、可以就地继续。
_Avoid_: 结束、关闭

**Repeat（循环播放）**:
对当前曲目反复播放的行为。它作用于单曲，不推进曲库。
_Avoid_: Loop、单曲循环

**切歌 (Track Switch)**:
把选中曲目改为相邻曲目（上一首 / 下一首）的动作。切歌只由用户点击触发，不会自动发生，也不等于播放。
_Avoid_: 换曲、Next、上一曲

**进度 (Progress)**:
当前播放位置相对于曲目总时长的位置，可表示为毫秒位置或百分比，两者可互相换算。

### 界面

**主题 (Theme)**:
面板视觉的一组可替换 token（颜色、圆角、阴影、描边）。

**玻璃拟态 (Glassmorphism)**:
本项目唯一实现的主题：半透明浅色控件 + 细描边 + 柔阴影，压在浅色渐变底上。
