# AudioPlayer
___
![AudioPlayer](/img/mainScene.png "AudioPlayer")

Java Audio Player (WAV and MP3 music files)
Audio Player will read all WAV and MP3 music files on songs directory

PS: if didn't have songs directory program will auto create one. <br>
Usage: double-click on jar file.

## Functions
___
* This Audio Player will search the "songs" directory for all the WAV and MP3 music files (upper or lower case extension) and list all the music in the left-side music list, both formats mixed.
* A track is listed under its file name without the extension. Only when several files share that name, such as `a.wav` and `a.mp3`, those tracks are listed with the extension so you can tell them apart. Each one plays its own file.
* Choose a song from the left list, then press the round play button (or Space) to start it; the Stop button activates once playback begins.
* The main control row is **previous / play-pause / next / stop + Repeat**. Previous and Next jump to the neighbouring track, wrapping around at both ends; if music is playing they carry on playing from the start of the new track, otherwise they only move the selection.
* A track reaching its end stops playback. Tracks are **not** advanced automatically - use Next, or pick from the list.
* Repeat plays the current track over and over. It applies to the single track only, and is cleared automatically when you pause or stop.
* If a track can't be played (missing or damaged file, unsupported format, audio device not available, or a read error halfway through), a message tells you which track and why. Playback stops, the track stays in the list and stays selected, and the program keeps running.
* If you add new song file into "songs" directory, click "Refresh Music List" button to refresh music list.
* While music is playing the left list and the refresh button are disabled, so a stray click can't drop the current track.
* **Progress bar with time display**: Shows current playback time and total duration (MM:SS format). Drag the slider to seek to any position; the handle appears on hover.
* **Space key control**: Press Space to play/pause when music is playing or paused.
* **Glassmorphism UI**: the whole panel is custom-painted from a single theme token object - see `docs/adr/2026-10-10-glassmorphism-theme-only.md` and `prototype/button-style-prototype.html`.
* 播放是流式的：一边读曲目（MP3 则一边解码）一边写进输出音频线，不会把整首装进内存，32 分钟的大文件也能立刻开播。常驻内存只有约一秒的读缓冲；MP3 另有一份索引，每分钟音频约 20 KB。见 `docs/adr/2026-11-20-streaming-engine-behind-the-seam.md` 与 `docs/adr/2026-12-27-frame-source-seam.md`。同一首停止后再播只回零，不重新打开音频线。

## Supported Formats
___
* **WAV**: linear PCM only.
* **MP3**: Layer III only (MPEG-1, MPEG-2 and MPEG-2.5), constant or variable bitrate, mono or stereo. Layer I, Layer II and free-format files can't be played.

Known limitations of MP3 tracks:

* **Repeat is not gapless.** There are a few tens of milliseconds of silence at the loop point, and the total time is longer than the real music by the same amount. Encoders add this padding at the start and the end of the file, and the player doesn't trim it.
* **Damaged MP3 frames.** Playback goes on past them and the progress bar stays accurate. A damaged MP3 frame is normally replaced by a very short silence, but when only its main data is damaged the decoder can't tell, and you hear a short burst of noise instead.

## Build & Run
___
Building needs JDK 25 or newer and Maven. Run every command from the project root.

* **Build**: `mvn clean package` compiles, runs all assertion suites, packages the jar, checks that it can decode MP3 on its own, and writes `AudioPlayer.jar` to the project root. Any failing suite or check aborts the build and no jar is produced there. Keep the `clean`: without it, a failed build leaves the previous jar in place.
* **Skip the assertions**: `mvn clean package -DskipTests`. Use this on a machine without a graphical environment, because `PaintDifferentialTest` has to open a window. The switch also skips the check of the packaged jar, so a jar built this way hasn't been verified to contain the complete MP3 decoder.
* **Run**: needs JRE 25 or newer. Double-click the jar, or run `java -jar AudioPlayer.jar`. The program looks for `songs/` in the working directory, so keep that directory next to the jar and start it from there.
* **Downloads stay in the project**: Maven puts plugins and dependencies in `.m2/` under the project root (set in `.mvn/maven.config`), not in the user-wide `~/.m2`. The first build needs network access.

To regenerate the preview images of the panel (needs a graphical environment):

```
mvn test-compile
java -cp target/classes:target/test-classes PreviewRenderer prototype/render
```

The PNG files go to `prototype/render/`, which git ignores and `mvn clean` deletes. The paint benchmark runs the same way: replace `PreviewRenderer prototype/render` with `PaintBench`. On Windows the class path separator is `;` and the class path must be quoted: `-cp "target/classes;target/test-classes"`.

## Releasing
___
Pushing a tag that starts with `v` publishes that version on the GitHub Releases page. GitHub runs the same `mvn clean package`, and if every suite and the jar check pass, it attaches `AudioPlayer.jar` and the release notes. If the build fails, nothing is published.

```
git tag v1.3.0
git push origin v1.3.0
```

The release notes come from `docs/releases/<tag>.md` when that file exists; a first line of the form `# Title` becomes the title of the release. Without the file, the notes are generated from the commit subjects since the previous tag. To preview them: `bash .github/scripts/release-notes.sh v1.3.0 /tmp/release`.

## Third-party Software
___
`AudioPlayer.jar` contains one third-party library, merged in unmodified:

| Library | Version | License | Source code |
| --- | --- | --- | --- |
| JLayer (`com.github.umjammer:jlayer`), an MP3 decoder | 1.0.7 | GNU LGPL 2.1 | https://github.com/umjammer/jlayer/tree/1.0.7 |

The full license text is in [`src/main/resources/META-INF/licenses/jlayer-LGPL-2.1.txt`](src/main/resources/META-INF/licenses/jlayer-LGPL-2.1.txt). The build also puts it in the jar, under `META-INF/licenses/`, so anyone who receives only the jar gets it too.

## Known Issue
___
 * High usage of CPU (fixed)
   * The music monitor function does too much condition.
   * Create redundant new threads, old threads can continue to be reused without the need for new threads.
   * (2026-10-14 复核) 监视线程与线程池并不是热点：实测每帧那约 40KB 的分配大头是 Swing 画子控件本身，不是本项目的自绘代码。数字与结论见 `docs/specs/2026-10-10-glassmorphism-ui-rebuild.md` 的「性能优化」一节。

## TODO:
___
 * Make music could resume at pause position (√)
 * Implement Music play repeat (√)
 * Refresh Music Play List (√)
 * Use Thread Pool to re-implement MusicControlPanel (√)
 * ~~Implement Key(KEYPAD 0 or number 0) to Play or Pause Music when Audio Window is on focus~~
 * **Progress bar with seek functionality (√)**
 * **Space key play/pause control (√)**
 * Modern progress bar UI with gradient track and glow thumb (√)
 * **Glassmorphism UI rebuild following `prototype/button-style-prototype.html` (√)**
 * **Previous / next track switching with wrap-around (√)**
 * **降低 CPU 与内存开销 (√ 2026-10-14)**: 绘制路径的对象复用、进度条精确重绘范围、列表悬停只重绘变化的两行、同曲音频复用。基准工具 `src/test/java/PaintBench.java`，数字见 spec 的「性能优化」一节
 * More Feature(maybe)...