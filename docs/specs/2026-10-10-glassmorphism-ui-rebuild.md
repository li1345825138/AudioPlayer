# Glassmorphism 界面重构 + 上一首/下一首切歌

**Status**: ready-for-agent
**Date**: 2026-10-10
**Source**: `/grill-with-docs` 会话（原型 `prototype/button-style-prototype.html`）
**Related**: `CONTEXT.md`、`docs/adr/2026-10-10-glassmorphism-theme-only.md`、`docs/adr/2026-10-10-null-absolute-layout.md`

> 本规格未发布到 GitHub Issues：本机没有 `gh` 命令，也没有可用的 token。待 `gh` 可用后按本文件建 issue（标签 `ready-for-agent`）。

---

## Problem Statement

播放器界面现在是 Swing 默认外观：带边框的金属质感方块按钮、按钮上写着 "Play" / "Stop" / "Refresh Music List" 的文字而非图标、系统默认滚动条、朴素的进度条。整套外观与我在 `prototype/button-style-prototype.html` 里已经确认过的 Glassmorphism 设计完全脱节——原型里量好的圆角、阴影、半透明层次、图标一个都没落地。

同时，原型的主控制行是 **上一首 | 播放 | 下一首 | 停止 | 循环**，而现在的程序只有播放 / 停止 / 循环 / 刷新：选中一首歌之后想换到相邻曲目，只能回到左侧列表里用鼠标找，播放中没有快捷的相邻切换方式。

另一个隐患：界面状态是由外部线程反过来操作具体控件来驱动的——`MusicThreadMonitorRunnable` 通过拿到 `JButton` 引用再 `setText("Play")` 来改变界面。一旦按钮从文字变成图标，这种驱动方式就失去了意义，而外部代码却已经被这些控件 getter 绑死。

## Solution

按原型把整个控制面板重做成 Glassmorphism 风格：左侧曲库列表、中间标题行、主控制行（图标按钮 + 自绘 Repeat 复选框）、刷新按钮、底部进度条（自绘 track / fill / thumb）全部换新，压在浅灰→淡紫渐变底上。图标用 `Path2D` 自绘成 Material 风格，不引入任何第三方依赖。

主控制行补上 **上一首 / 下一首**，点击时如果正在播放则无缝切到相邻曲目从 0 续播，如果已停止则只改变选中与标题。**不会自动切歌**——一曲放完仍然是停止。

面板不再对外暴露"给我那个按钮"式的 getter，改为暴露播放语义（`setPlaybackState(MusicStatus)`、`setLibraryEnabled(boolean)`、`selectTrack(int)`），界面该显示什么图标、该启用什么，全部由面板自己决定。

窗口放大到原型比例（约 760×420），保留绝对定位、固定不可缩放。可测的播放逻辑抽到一个不碰 Swing、不碰音频的 `PlaybackModel` 里，配手写断言测试。

## User Stories

1. 作为播放器的使用者，我想在左侧看到带样式的曲库列表，而不是系统默认滚动条里的白底文字，这样整个程序的观感是完整一致的。
2. 作为使用者，我想让当前选中的曲目以明显的填充色高亮，这样我一眼能看出正在对哪一首操作。
3. 作为使用者，我想让鼠标经过曲目条目时有轻微的背景变化，这样我能确认哪些条目可点。
4. 作为使用者，我想在右侧看到居中的曲目标题，而不是一句 "<== Select Music From Left Side First" 的英文提示长期占据视线。
5. 作为使用者，我想通过一个大的圆形主按钮播放 / 暂停，这样主操作在视觉上最突出。
6. 作为使用者，我想让主按钮在播放态显示暂停图标、在停止态显示播放图标，而不是靠按钮上的文字变化来判断状态。
7. 作为使用者，我想点击"下一首"切到曲库中的下一首，这样我不用回到列表里用鼠标找。
8. 作为使用者，我想点击"上一首"切到曲库中的上一首。
9. 作为使用者，我想在曲库最后一首上点"下一首"时回到第一首，这样切歌不会走到死路。
10. 作为使用者，我想在曲库第一首上点"上一首"时回到最后一首。
11. 作为使用者，我想在播放中点"下一首"时新曲目立刻从 0 开始播放，这样切歌不打断我听歌的连续性。
12. 作为使用者，我想在停止状态点"上一首 / 下一首"时只改变选中和标题、不出声，这样我可以先浏览再决定播哪首。
13. 作为使用者，我想在切歌后看到左侧列表的选中项同步跟着移动，这样两边不会显示矛盾的信息。
14. 作为使用者，我想在切到列表可视区域外的曲目时列表自动滚动到可见位置。
15. 作为使用者，我想让"停止"按钮在播放中才可用、停止时不可用，这样按钮的可点性反映当前可做的操作。
16. 作为使用者，我想让 Repeat 复选框在播放中才可勾选，并且停止 / 暂停时自动回到未勾选，这样不会留下"以为在循环其实没有"的错觉。
17. 作为使用者，我想让 Repeat 复选框在没有选中曲目或没有播放时呈现为不可用的淡出外观。
18. 作为使用者，我想让 Repeat 复选框也是自绘的方形勾选框，而不是系统默认样式的方框。
19. 作为使用者，我想在底部看到自绘的进度条：细的圆角轨道、紫色渐变已播放部分、当前时间与总时长分列两侧。
20. 作为使用者，我想在鼠标悬停到进度条上时看到圆形的拖拽把手，平时它隐藏起来不打扰视线。
21. 作为使用者，我想在拖动进度条时让把手放大，这样我能确认抓住了它。
22. 作为使用者，我想拖动进度条跳到任意位置，并且拖动过程中时间显示不要被后台播放位置覆盖回去。
23. 作为使用者，我想在播放中看到当前时间每秒更新、总时长显示为当前曲目的真实长度。
24. 作为使用者，我想点击"Refresh Music List"从 `songs/` 目录重新读取曲目，并且这个按钮在播放中不可点击。
25. 作为使用者，我想在播放中不能点左侧曲库切换曲目（沿用现有行为），避免播放中误触把当前曲目丢掉。
26. 作为使用者，我想让整个面板压在浅灰到淡紫的渐变底上，这样半透明的浅色控件才有层次感。
27. 作为使用者，我想让标题栏显示曲目名（文件名去掉 `.wav`），和左侧列表里的文字一致。
28. 作为使用者，我想让窗口比现在更大一些以容纳新布局，但仍然固定不可缩放、居中显示。
29. 作为使用者，我想按空格键播放 / 暂停，与现有行为一致。
30. 作为使用者，我想在 `songs/` 目录没有任何 wav 文件时仍然看到明确的警告弹窗，而不是一个空白界面。
31. 作为使用者，我想在一曲播放到末尾时看到播放器回到停止态、进度归零、主按钮变回播放图标（**不会**自动跳到下一首）。
32. 作为使用者，我想在点"停止"之后进度归零、Repeat 取消勾选、左侧曲库与刷新按钮恢复可用。
33. 作为使用者，我想让暂停后仍然无法拖动进度条（沿用现有行为），只有播放中才能定位。
34. 作为维护者，我想让界面状态由面板的语义 API 驱动，这样外部线程不需要知道按钮长什么样、写着什么字。
35. 作为维护者，我想让"是否暂停"只有一个真相，而不是面板里一个 `isPause` 布尔值加音频流里一个 `MusicStatus.Pause` 各说各话。
36. 作为维护者，我想让可测的播放逻辑集中在一个不依赖 Swing 与音频的模型里，这样我能在无图形环境下用普通 JVM 跑断言测试。
37. 作为维护者，我想在改动切歌 / 进度换算 / 状态迁移后能靠自动化测试发现回归，而不是每次都手动点界面。
38. 作为维护者，我想把视觉 token 收敛到一个 `Theme` 对象里，这样以后调整颜色圆角只改一处。
39. 作为维护者，我想消除播放启动路径上的自旋忙等（`while (!isPlaying());` 占满一个核），改为阻塞等待。

## Implementation Decisions

### 模块与接口

**新增 `PlaybackModel`（播放模型）**——唯一测试缝，不引用任何 Swing 或音频类型：

- 状态：曲库（曲目名有序列表）、选中索引、播放状态、进度（毫秒位置与总时长）。
- 迁移：`setLibrary(names)`、`selectTrack(index)`、`next()`、`previous()`、`play()`、`pause()`、`stop()`、`seekTo(ms)`、`beginSeek()`、`endSeek(ms)`、`setDurationMs(ms)`、`tick(positionMs)`、`onTrackEnded()`。
- 查询：`getSelectedIndex()`、`getSelectedTrack()`、`getTrackCount()`、`getState()`、`getPositionMs()`、`getDurationMs()`、`getProgressPercent()`、`isSeeking()`。
- 切歌不自动发生：模型里没有任何"曲末推进下一首"的迁移。

**新增 `Theme`（主题 token 对象）**——颜色 / 圆角 / 阴影 / 描边 / 字号 / 字体族的取值集合，绘制代码只读 token。本期只提供一个 Glassmorphism 实现，绑定写在一处（见 ADR：只固化 Glassmorphism）。

**界面字体为中文楷体**，由 `Fonts` 按候选链解析出实际可用的族名（`KaiTi` / `楷体` / `STKaiti` / `华文楷体` / … ），全无则退回中文族再到逻辑无衬线——Swing 对不认识的族名不报错、会静默回落到 Dialog，所以必须显式探测而不能硬写名字。时间标签不另配等宽字体：实测 KaiTi 十个数字都是 6px 等宽，"8:88" 与 "1:11" 同为 24px，不会跳动。

**`MusicControlPanel`**——重写为视图 + 事件转发：

- 持有 `PlaybackModel` 与音频引擎的引用。原来那套 `switch (getActionCommand())` + 按钮文本当命令的分发被删掉，按钮改绑语义方法。
- 对外暴露的语义 API 收敛成三个（`MusicThreadMonitorRunnable` 是唯一调用方）：
  - `isCurrentSession(PlaybackSession)` —— 这个会话是否还是当前会话；
  - `updateProgress(PlaybackSession)` —— 喂入真实播放位置；
  - `endSession(PlaybackSession)` —— 会话收尾（曲目播完或引擎启动超时），已被取代时直接忽略。
  - 计划中的 `setPlaybackState(MusicStatus)` / `setLibraryEnabled(boolean)` / `selectTrack(int)` **没有实现**：状态与启用态由面板内部在状态迁移动点上直接刷新，外部若能任意设状态，反而能造出模型推不出来的组合。`setPauseFlag(boolean)` 按"单一状态真相"的要求删除，未保留。
- 播放会话用 `PlaybackSession` 类型承载（引擎 + 会话代号）。代号不再作为裸 `long` 在方法间流传，判活与失效都走这个类型；对象同一性即代号相等。<br>**2026-10-14 修订**：这条被读了两层。当时实现的是面板里的一个嵌套壳（引擎 + 代号），它只是转发，属于浅模块；真正的**播放会话**已经提升为顶层 `PlaybackSession`（见 docs/adr/2026-10-14-playback-session-seam.md），面板里那个壳改名 `LegacySession` 并在下一步删除。这一条里「不传裸 long 代号、判活用对象同一性」的要求被新模块照单执行。
- **删除** `getPlayPauseMusicBtn()` / `getStopMusicBtn()` / `getRefreshMusicListBtn()` / `getLoopCheckBox()`。
- 自绘组件：`progressSlider` 继续用 `JSlider` + 自定义 `BasicSliderUI` 子类（保留现有的拖动 / 定位逻辑），track、fill、thumb 改为按 `Theme` 绘制；曲库列表通过 `DefaultListCellRenderer` 子类自绘条目与选中态；`JScrollPane` 换成细自绘滚动条；主控制行的图标按钮用自绘 `JButton` 子类（`paintComponent` + `Path2D` 图标 + hover / pressed / disabled 三态）；Repeat 用自绘 `JCheckBox` 子类。

### 状态迁移表

下表是本次实现的权威行为（原型 JS 的 `setPlaying` / `setProgress` / 列表点击处理是它的来源，"选中即更新标题"沿用现有代码）：

| 当前 | 操作 | 新状态 | 界面影响 |
|---|---|---|---|
| Stopped | 选中曲目 | Stopped | 标题 = 曲名；进度归零；停止禁用；Repeat 禁用且取消勾选；播放 / 上一首 / 下一首可用 |
| Stopped | 播放 | Playing | 主按钮 ← 暂停图标；停止可用；Repeat 可用；曲库与刷新禁用；进度可用 |
| Playing | 暂停 | Paused | 主按钮 ← 播放图标；停止可用；Repeat 禁用；曲库与刷新仍禁用；进度禁用 |
| Paused | 播放 | Playing | 主按钮 ← 暂停图标；Repeat 可用；进度可用 |
| Playing / Paused | 停止 | Stopped | 进度归零；停止禁用；Repeat 禁用且取消勾选；播放 / 刷新 / 曲库恢复可用；选中不变 |
| Playing | 播放到曲末 | Stopped | 同"停止"，选中不变；**不切下一首** |
| Playing | 上一首 / 下一首 | Playing（新曲目从 0 开始） | 标题与列表选中同步；进度归零 |
| Stopped | 上一首 / 下一首 | Stopped（只换选中） | 标题与列表选中同步；进度归零 |
| 任意 | 刷新曲库 | 不变 | 标题复位为占位文案；选中清空（沿用现有行为） |
| 任意 | 曲库为空 | — | `JOptionPane` 警告弹窗（构造时与刷新时各一次），沿用现有行为 |

### 其它决定

- **零第三方依赖**：图标用 `Path2D` 自绘 Material 风格路径，不引入 FlatLaf / 图标库。
- **布局**：保留 `setLayout(null)` + 绝对定位，窗口放大、`setResizable(false)`、屏幕居中（见 ADR：保留 null 绝对布局）。面板设计尺寸 `760×380`，窗口大小由 `pack()` 按内容区加平台边框派生——本机实测内容区 760×380、含边框窗口 770×410，即原目标的"约 760×420"。
- **背景**：面板 `paintComponent` 画浅灰→淡紫线性渐变；**不做模糊**（Swing 无 `backdrop-filter`）。
- **状态词汇复用（2026-10-14 修订）**：播放状态的类型从音频引擎搬到领域侧，命名 `PlaybackState {Stopped, Paused, Playing}`（取值与 `CONTEXT.md` 的术语一致，原先的 `Stop` / `Pause` 是枚举名与术语表对不上）。本行原先写的「不新造 `PlaybackState` 枚举，复用 `AudioStreamRunnable.MusicStatus`」作废——**领域类型不该由音频引擎拥有**，那样连唯一被测的模型模块都要反过来 import 音频实现（见 docs/adr/2026-10-14-playback-session-seam.md）。
- **单一状态真相**：`PlaybackModel` 持有的状态取代面板里的 `isPause` 布尔值；`isPause` 与 `setPauseFlag` 不再作为独立字段存在。
- **消除自旋忙等**：播放启动路径上的 `while (!this.musicRunnable.isPlaying());` 换成显式等待，不再空转占核。
- **键盘**：只保留空格播放 / 暂停；不新增 ←/→/S 快捷键。
- **Repeat 语义**：作用于单曲（`Clip.loop`），不推进曲库。
- **音频引擎**：`AudioStreamRunnable` 的对外行为不变（`MusicStatus` 的三个取值与含义保持）。三处例外经事后追认：一是为消除自旋忙等而新增的状态信号与 `awaitPlaying(timeout)`；二是 `pauseAudioStream()` 里把 `status = Pause` 挪到 `clip.stop()` 之前——否则在"已 stop、状态还没写成 Pause"的瞬间，监视线程会看到"既没在播也没暂停"而误判成曲目播完，把界面打回停止态；三是下面这一组（`Clip` 语义用错导致的切歌后暂停/自停）。
- **`Clip.loop()` 不是设置项，是播放动作**：官方文档说 `loop(count)` *Starts looping playback from the current position*，`count = 0` 表示*停止循环并继续播到结尾*；`start`/`stop` 都不重置播放位置。原先 `setRepeat()` 直接 `clip.loop(...)`，等于把播放指令当开关用——在"引擎已创建但还没开播"的窗口里调用它会凭空起播。现在 `repeat` 是引擎自己的标志位，只在 clip 真在运行时才用 `Clip.loop` 切换，播放时由 `run()`/`resumeAudioStream()` 统一按标志决定 `loop()` 还是 `start()`。
- **启动途中被暂停**：`pauseAudioStream()` 若在 `run()` 之前到达，只置状态与标志、不误发播放指令；`run()` 看到标志就放弃本次播放。`resumeAudioStream()` 负责从暂停处续播，与 `run()` 走同一段开始播放的逻辑。
- **"播完了"不能由轮询 `clip.isRunning()` 判定**（这是"点下一首/上一首音乐自己停"的真正成因）：`clip.start()` 是异步的，`isRunning()` 要过一会儿才变 true。监视线程启动后紧接着问一次，拿到 false，就判定"曲目播完"，把整个会话收尾——日志里表现为"监视线程启动"与"监视线程退出：isActive=false"落在同一毫秒。改用 `Clip` 的 `LineEvent.Type.STOP` 事件（文档：*sent when a line ceases ... in response to a stop request, **or because the end of media has been reached***）把状态收成 Stop，`isActive()` 直接读状态——`run()` 里状态是同步置上的，所以刚起播时立即为真，不再有竞态。附带删掉了无人使用的 `isPlaying()` / `isPause()`。
  - 诊断日志的文件 I/O 恰好能拖慢那几毫秒把该竞态挡住，所以它一度"看起来修好了"；`Diag` 因此改为默认关闭、用 `-Daudioplayer.diag=true` 显式打开。
- **循环播放时进度位置要取余**：`DataLine.getMicrosecondPosition()` 文档写明它量的是*the number of sample frames rendered from the line **since it was opened***——循环时该值一路累加、永远超过总时长，被钳制后时间表就停在末尾不回零。`getCurrentPosition()` 现在对总时长取余，非循环播放时该值不超过总时长，取余是恒等变换。
- **等出声不设固定超时**：`Clip` 会把整段音频预加载进内存（本项目 `songs/` 那首是 32 分钟 / 320MB），`clip.open()` 耗时不可预期。原先等 3 秒即判定"启动失败"，现在只在"会话被停止/切歌取代"或"用户按了暂停"时停止等待。
- **被取代的启动要自己关掉 Clip**：会话在启动途中被停止/切歌取代时，刚 `setMusicProperties()` 打开的那个 Clip 原先没人关，快速连点切歌会持续泄漏 mixer line，攒够后 `AudioSystem.getClip()` 失败会让程序 `System.exit(-1)`。
- **关闭音频流动幂等**：被取代的启动与取而代之的停止会来关同一个引擎，第二次关闭一旦抛异常就会走到 `stopMusic` 里的 `System.exit(-1)` 把整个程序带走；`closeAudioStream()` 现在靠 `closed` 标志保证可重复调用。
- **进度条拖动会留下把手拖尾**：拖动时上层按把手矩形（实测 `repaint(11,6,19,18)`，每次 x 只挪 1px）申请重绘，而把手画出的白描边有一半在把手轮廓之外、紫色光晕还要再外扩 4px——**超出这 19×18 的部分永远不落在任何一次重绘范围里**，擦不掉，攒起来就是一条拖尾（截图采样为纯 `FFFFFF`、沿拖拽路径重叠成带，与"白环 + 光晕"吻合）。修法是让滑块把任何"小于自身"的重绘申请扩成整块重绘：滑块很小又自带背景，整块重绘最省事。**注意：把滑块改成不透明自铺背景并不能解决**——它确实会擦，但只在被要求的那一小块里擦。定位手段是在滑块里记录每次 `repaint` 的矩形与调用栈（`-Daudioplayer.diag=true`），而不是继续推理。

- **视觉验证**：用离屏渲染把面板画成 PNG 自查并迭代，交工时附 PNG；真实窗口由用户验收。

## Testing Decisions

**什么叫好测试**：只断言 `PlaybackModel` 的**外部行为**——给定曲库与一串操作，观察选中索引、播放状态、进度值这些对外可见的结果。不断言它内部用了哪个集合、不测 Swing 组件、不测绘制像素、不测音频输出。

> 2026-10-14 追加了两条例外：进度条局部重绘的**逐像素差分自检**（`test/PaintDifferentialTest.java`）——它测的正是绘制像素，因为那条规则一旦改错就会复发拖尾，而拖尾只能靠看像素发现；以及**播放会话的时序断言**（`test/PlaybackSessionTest.java`）——引擎坐在接缝后面用内存替身，所以那些原本只能靠真机复现的时序（装载中被取代、同一引擎反复复用、引擎自己停下、出声失败）现在可以断言。理由分别见文末「性能优化」与本 ADR：docs/adr/2026-10-14-playback-session-seam.md。

**要测的模块**：只有 `PlaybackModel` 一个。具体覆盖：

- 切歌环绕：末尾 `next()` 回到 0；开头 `previous()` 回到末尾；单曲曲库下的 next / previous 停留在自己。
- 切歌不自动发生：`onTrackEnded()` 之后状态为 Stopped 且选中索引不变。
- 状态迁移合法性：按上表逐行验证（尤其是 Paused → Playing 的续播、Stop 之后不能"继续"只能重新播放）。
- 曲库为空 / 未选中曲目时 `play()` 不产生 Playing。
- 进度换算：`seekTo(ms)` 的钳制（负值取 0、超长取总时长）、`getProgressPercent()` 的取整、`tick(positionMs)` 不覆盖正在 seek 的位置（该保护逻辑从现有 `isSeeking` 迁入模型）。
- 切换曲库后选中与进度复位。

**测试如何运行**：仓库现在零测试、零构建工具、零第三方依赖，本次也不引入 JUnit 或构建工具。做法是建立独立的测试源根，写一个极小的断言工具（累计失败数，末尾以非零退出码表示失败），测试类带 `main` 入口，用 `javac` / `java` 直接跑：

```
javac -encoding UTF-8 -d out src/*.java
javac -encoding UTF-8 -cp out -d test-out test/*.java
java -cp out:test-out PlaybackModelTest
```

这保持了"纯 JDK + 单个可分发 jar"的分发方式。

**既有先例**：没有。本仓库此前不存在任何测试，本次是第一次建立测试源根与运行方式——因此断言工具要尽量小、无魔法，让下一个人一眼看懂怎么加用例。

**离屏渲染 PNG 不算自动化测试**：它是本次视觉自查的手段（渲染面板到 `BufferedImage` 再落盘 PNG），用于人工比对我与原型，不进入断言套件。

## Out of Scope

- 原型中另外 7 种风格（Neumorphism / Material Flat / Gradient Rounded / Spotify Circular / Minimal Icon / Retro Pixel / Outline Ghost）及其风格切换器。
- 真实的背景模糊（`backdrop-filter` 等效实现）。本期只做渐变底。
- 自动切歌：一曲放完自动播下一首，或"选中即播放"。
- 新增键盘快捷键（←/→ 切歌、S 停止、数字键切风格）。
- 高 DPI / 字体缩放自适应、窗口可缩放、改用 `LayoutManager`。
- `AudioStreamRunnable` 的内部重构（含 `initialAudioStream()` 失败时 `System.exit(-1)` 的既有行为，保持原样）。
- 引入 JUnit、Gradle / Maven 或任何第三方依赖。
- 上线 / 打包 / 分发流程变更。
- 播放以外的功能（音量、均衡器、播放列表持久化等）。

## Further Notes

- **勾选标记不是原型那一段折线**：原型复选框里用的是圆形箭头的一段残留折线（`1 4 1 10 7 10`），在 10px 尺寸下读起来是一个游离的墨点。实现改用规整的对勾——复选框表达的是"选中"，对勾才是它该有的形状。这是本规格未授权的一处视觉偏离，交由验收方裁决。
- 规格成文时列出的面板 API（`setPlaybackState` / `setLibraryEnabled` / `selectTrack`）未按字面实现，实际 API 与理由见「Implementation Decisions」。这是规格自相矛盾（既要求删 `setPauseFlag`，又把它列进对外 API）后，按「单一状态真相」收敛的结果。
- `README.md` 的功能说明随本次改动同步更新（原文还在讲按钮上写着 "Play" 和 "Loop check box"）。
- 交付物：离屏预览图在 `prototype/render/`（由 `tools/PreviewRenderer.java` 生成，随仓库提交）；测试运行方式见「Testing Decisions」。
- **一处未经提问而沿用的行为**：播放中左侧曲库与刷新按钮不可点击（现有代码如此，原型里列表始终可点）。这一条与原型不一致，是有意沿用现有行为、避免播放中误触丢曲目。若验收时认为原型行为更好，改回只是一行启用态的问题。
- **暂停时不能拖动进度条**同样是沿用现有行为（`pause` 分支调用 `setProgressEnabled(false)`）。
- 本次重构不改变 `songs/` 目录约定、不改变只识别 `.wav` 的筛选规则。
- 规格落在仓库文件中而未建 GitHub issue，原因见文首说明。
- 视觉 token 集中在一个 `Theme` 对象里：默认渐变底色、圆角、阴影数值都属于可调项，验收时若对观感有意见，应改 token 而不是改绘制逻辑。

---

## 性能优化（2026-10-14）

**Status**: ready-for-agent
**Related**: `docs/adr/2026-10-14-precise-slider-repaint.md`、`docs/adr/2026-10-14-single-slot-audio-reuse.md`

### Problem Statement

界面完成之后，播放时的 CPU 占用仍然偏高，堆上也在持续生成短命对象。动手之前先要弄清代价花在哪，否则只是照着"看起来像浪费"的地方改。

### Solution

**先建基准，再改代码。** 新增 `tools/PaintBench.java`：把面板的若干状态反复渲染到 `BufferedImage`，用 `ThreadMXBean.getThreadAllocatedBytes()` 统计每帧堆分配，产出"平均帧耗时 + 每帧分配字节数"。改动前后各跑一次，用数字说话，而不是用直觉。

改动按收益落在这四处：

1. **进度条重绘范围**：从"局部申请一律扩成整块"改成精算（当前把手 ∪ 上一次把手 ∪ 已播放那一段，再按绘制溢出外扩）。范围计算与那条"填充渐变随长度伸缩"的约束是绑死的，见对应 ADR。
2. **列表悬停只重绘变化的两行**：原来是鼠标每移动一像素就 `musicList.repaint()` 整表，连带把左栏实底整条重铺。
3. **绘制期对象复用**：`Gfx.softShadow` 的每圈 `Color`/`BasicStroke` 按 Shadow token 缓存（悬停时一个按钮原本是 8 个 Color 加 8 个 BasicStroke）；`Icons.check` 的变换后 Shape 与复选框的两种描边改为构造期各建一次；列表条目渲染器一次 `getFontMetrics()` 不再取两回；`formatTime` 不再走 `String.format`（每 tick 两次）；`Gfx.antialias` 不再顺手开文字抗锯齿，只在真的 `drawString` 的画笔上开。
4. **音频不再重复解码**：同一首曲目复用已解码的引擎，见对应 ADR。同时给"等它出声"的那个循环补了失败出口：出声本身报错时置 `failed`、把状态收成 Stop 并收尾一次，否则界面会停在"播放中"、而那个没有超时的循环会一直空转——这正是本轮要治的一类 CPU 问题。

**面板背景跳过左栏**：面板铺渐变时不再覆盖 `x < LIST_WIDTH`——那一列由列表实底自己铺，本来就被整个盖掉，属于重复填充。渐变只有纵向变化，少铺这一列像素不影响任何像素的取值。

### 实测（本机，`tools/PaintBench.java`）

| 场景 | 平均帧耗时 | 每帧分配 |
|---|---|---|
| 空闲（改动前 → 后） | 1340 µs → 1218 µs | 44124 B → 42562 B |
| 选中+悬停 | 1356 µs → 1227 µs | 41339 B → 39517 B |
| 播放中 | 1246 µs → 1126 µs | 44636 B → 43808 B |
| 播放中+悬停进度条 | 1425 µs → 1300 µs | 44981 B → 43471 B |
| 拖动一步 | 整块 12704 px²，113 µs → 精算 6336 px²，92 µs | 9016 B → 9248 B |

**这些数字要照实读**：

- 整窗重绘只快了约 9%，每帧分配只降了约 3%。把分配按控件分组量过：面板自己的渐变底只占 2.5 KB，控制行约 19.8 KB，曲库列表约 16.5 KB。**每帧那 40 KB 的大头是 Swing 自己画子控件产生的**（标签文字排版、单元格渲染器的属性变更机制等），不是面板的自绘代码。上面第 3 项清掉的那些对象加起来只有 1~2 KB，属于"确实该清，但不是大头"。
- 拖动一步耗时只降了约 1.2 倍，跟面积比（2 倍）对不上：最贵的那部分（已播放那一段的渐变）在两种口径里都要重画。**进度越靠前省得越多，接近满进度时几乎不省。**
- 真正的大头是音频：原来每按一次播放都把整首重新读盘解码（本机那首 32 分钟的约 323 MB）。这一项省下的是秒级 CPU 与数百 MB 的瞬时冲刷。

### Testing Decisions

- `tools/PaintBench.java` 是**一次性工具**，不打进 jar、不进 `build.sh`、不设阈值。离屏耗时在不同机器与负载下波动大，拿它当回归门禁只会假报警。它只产出数字。
- `test/PaintDifferentialTest.java` **进 `build.sh`**，与 `PlaybackModelTest` 一起跑。它建窗口取真实几何，逐像素验证进度条的重绘范围：盖得住真正变化的每一个像素，且按该范围局部重绘与整块重绘完全一致。写成的当场就抓出了"忘了把已播放那一段算进去"这个真错误。
- **零视觉变化的验证方式**：拿 `git show HEAD:<file>` 取出改动前的源码、单独编译渲染一遍，与改动后的 `tools/PreviewRenderer.java` 输出逐字节比对。7 张预览 PNG 全部一致。

### Out of Scope

- 改成 `SourceDataLine` 流式播放（常驻内存能降到几十 KB，但要重写播放 / 暂停 / seek / loop / 时长）。
- 多首 LRU 音频缓存。
- 把渐变底、软阴影、控件各状态预渲染成位图（缓存深度本期只做"缓存不变对象"）。
- 任何视觉让步：悬停阴影层数保持 8 圈，`VALUE_STROKE_PURE` 保持开启。
- 改布局方式、引入第三方库。
- **缓存 `songs/` 目录扫描结果**：审计提过这一条，但扫描只在启动与显式点刷新时发生，其他路径本来就不重扫。加缓存只有失效逻辑、没有收益。

### Further Notes

- **驳回的一条审计结论**：审计把"进度条重绘范围被放大 37 倍"列为最大单项，据此选了"精确矩形"。实测下来面积只放大 2 倍、耗时 1.2 倍——因为填充渐变的颜色整段都会变，只能整段重画。决策当时基于的是静态阅读，不是实测。这条记在这里，是为了让下次"哪里最贵"的判断先落到基准上再落到代码上。
- **仍然留着的一处冗余**：进度条自己铺一遍背景渐变，而它所在的区域在面板那一层也铺过一次同样的渐变（滑块是非不透明的，靠祖先补底）。消掉它能省掉拖动路径上的一次渐变光栅化，代价是动到"自擦"那条设计——本期按验收口径不做。
- **音频复用无法在本机验证**：本机没有音频设备，整条播放路径跑不起来。复用引入的时序（回零与出声按序、关闭过的引擎不再复用）只经过编译与代码审读，需要宿主 Windows 上按验收清单实测：同一首「停止→播放」不应有加载停顿；「播放中按下一首」在单曲库下不应重新加载；切到别的曲目再切回来应当重新加载。
- **缓存只在加载完成后才发布**：因此"不再读盘"只对已经加载完成的那一首成立。加载途中再触发同一首会重新解一份，两份 PCM 会短暂共存（加载完成后先起的那一份被关掉）。这个窗口改动前就存在，本期只是把它记在案——单曲库那首 32 分钟的曲子在这个窗口按「下一首」会同时占约两倍内存。根治要把加载串行化，未做。
- `Diag` 的调用点仍然在实参处拼字符串（默认关闭时也照拼）。这些点每次播放只走几遍、不在每帧路径上，收益以微秒计，本期不做。
