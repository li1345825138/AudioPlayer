# AudioPlayer

A desktop player for local WAV files. The user picks a file from a list on the left and drives playback from a control panel on the right. This document fixes the words we use for that model; it is a glossary, not a spec.

## Language

### 曲库与曲目

**曲目 (Track)**:
`songs/` 目录下一首 WAV 文件在列表中的条目，以不含扩展名的文件名标识。
_Avoid_: 歌曲、音乐、Song、Music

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
本项目唯一的播放引擎实现：按帧顺序读 WAV 文件、写进输出音频线，写满即阻塞自然限速。常驻内存与曲目总长无关，只有约一秒的读缓冲。
_Avoid_: 预加载、整段解码、Clip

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
