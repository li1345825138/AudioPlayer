# AudioPlayer
___
![AudioPlayer](/img/mainScene.png "AudioPlayer")

Java Audio Player (only wav format music file)
Audio Player will read all wav format music files on songs directory

PS: if didn't have songs directory program will auto create one. <br>
Usage: double-click on jar file.

## Functions
___
* This Audio Player will search the "songs" directory for all the WAV music files and list all the music in the left-side music list.
* Choose a song from the left list, then press the round play button (or Space) to start it; the Stop button activates once playback begins.
* The main control row is **previous / play-pause / next / stop + Repeat**. Previous and Next jump to the neighbouring track, wrapping around at both ends; if music is playing they carry on playing from the start of the new track, otherwise they only move the selection.
* A track reaching its end stops playback. Tracks are **not** advanced automatically - use Next, or pick from the list.
* Repeat plays the current track over and over. It applies to the single track only, and is cleared automatically when you pause or stop.
* If you add new song file into "songs" directory, click "Refresh Music List" button to refresh music list.
* While music is playing the left list and the refresh button are disabled, so a stray click can't drop the current track.
* **Progress bar with time display**: Shows current playback time and total duration (MM:SS format). Drag the slider to seek to any position; the handle appears on hover.
* **Space key control**: Press Space to play/pause when music is playing or paused.
* **Glassmorphism UI**: the whole panel is custom-painted from a single theme token object - see `docs/adr/2026-10-10-glassmorphism-theme-only.md` and `prototype/button-style-prototype.html`.

## Known Issue
___
 * High usage of CPU (fixed)
   * The music monitor function does too much condition.
   * Create redundant new threads, old threads can continue to be reused without the need for new threads.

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
 * More Feature(maybe)...