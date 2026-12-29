#!/usr/bin/env bash
# 工单 01 的一次性原型：实测 com.github.umjammer:jlayer:1.0.7。
# 用法：bash .scratch/mp3-playback/prototype/run.sh [MP3 路径]
# 下载物、样本与 class 都落在 target/decoder-spike/（自带 .gitignore，不入库，也不碰 ~/.m2）。
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(git -C "$HERE" rev-parse --show-toplevel)
WORK="$ROOT/target/decoder-spike"
SONG=${1:-$ROOT/songs/月乃 - 穿花蛱蝶兰间舞.mp3}
BASE=https://jitpack.io/com/github/umjammer/jlayer/1.0.7
JAR="$WORK/lib/jlayer-1.0.7.jar"

[ -f "$SONG" ] || { echo "找不到 MP3：$SONG（songs/ 不入库，先从主检出复制过来）"; exit 1; }

mkdir -p "$WORK/lib" "$WORK/fixtures" "$WORK/classes"
echo '*' > "$WORK/.gitignore"
[ -f "$JAR" ] || curl -fsSL -o "$JAR" "$BASE/jlayer-1.0.7.jar"
echo "01aa0e795b58d6ab94cf6c7842236a768d33bb95f556422107884e82266ec540  $JAR" | sha256sum -c --quiet

# 样本由 ffmpeg 生成（WSL 里用 Windows 的 ffmpeg.exe）；没有 ffmpeg 时原型跳过相关小节。
FF=$(command -v ffmpeg || command -v ffmpeg.exe || true)
if [ -n "$FF" ] && [ ! -f "$WORK/fixtures/song.pcm" ]; then
    p() { case "$FF" in *.exe) wslpath -w "$1";; *) echo "$1";; esac; }
    ff() { "$FF" -nostdin -hide_banner -loglevel error -y "$@"; }
    # 左声道：扫频 + 噪声；右声道：另一组，两边内容不同
    SRC='aevalsrc=exprs=0.3*sin(2*PI*(200+150*t)*t)+0.2*random(0)|0.3*sin(2*PI*(900+40*t)*t)*sin(3*t)+0.1*random(1):s=48000:d=20'
    enc() { # 名字 采样率 声道数 其余编码参数
        local out="$WORK/fixtures/$1.mp3" sr=$2 ch=$3; shift 3
        : > "$out"
        ff -f lavfi -i "$SRC" -ar "$sr" -ac "$ch" -c:a libmp3lame "$@" "$(p "$out")"
    }
    enc m1-320-44k-st 44100 2 -b:a 320k
    enc m1-128-44k-st 44100 2 -b:a 128k
    enc m1-064-48k-st 48000 2 -b:a 64k
    enc m1-032-48k-st 48000 2 -b:a 32k
    enc m1-032-48k-mo 48000 1 -b:a 32k
    enc m1-vbr-44k-st 44100 2 -q:a 4
    enc m1-128-44k-noxing 44100 2 -b:a 128k -write_xing 0 -id3v2_version 0
    enc m2-064-22k-st 22050 2 -b:a 64k
    enc m2-032-24k-mo 24000 1 -b:a 32k
    enc m2-008-24k-mo 24000 1 -b:a 8k
    enc m2-008-16k-st 16000 2 -b:a 8k
    enc m2-008-24k-st 24000 2 -b:a 8k
    enc m25-016-11k-st 11025 2 -b:a 16k
    enc m25-008-8k-mo 8000 1 -b:a 8k
    # 只有左声道有声
    out="$WORK/fixtures/left-only.mp3"; : > "$out"
    ff -f lavfi -i 'aevalsrc=exprs=0.5*sin(2*PI*440*t)|0:s=44100:d=2' -c:a libmp3lame -b:a 128k "$(p "$out")"
    # 独立解码器的对照 PCM
    cp "$SONG" "$WORK/fixtures/song.mp3"; : > "$WORK/fixtures/song.pcm"
    ff -i "$(p "$WORK/fixtures/song.mp3")" -map 0:a -f s16le -c:a pcm_s16le "$(p "$WORK/fixtures/song.pcm")"
fi

cd "$ROOT"
javac -encoding UTF-8 -d "$WORK/classes" -cp "$JAR" "$HERE/DecoderSpike.java"
# 关掉 OmitStackTraceInFastThrow：否则热点里的 JVM 异常会没有栈也没有 message，统计不出抛出位置
java -XX:-OmitStackTraceInFastThrow -Dstdout.encoding=UTF-8 -cp "$JAR:$WORK/classes" DecoderSpike "$SONG" "$WORK/fixtures"

echo; echo "== 资源：把 .ser 逐个从类路径里拿掉再解 =="
for drop in sfd.ser l3reorder.ser au2lin.ser lin2au.ser; do
    rm -rf "$WORK/stripped"; mkdir -p "$WORK/stripped"
    unzip -q "$JAR" -d "$WORK/stripped"
    rm "$WORK/stripped/javazoom/jl/decoder/$drop"
    printf '拿掉 %-14s ' "$drop"
    java -Dstdout.encoding=UTF-8 -cp "$WORK/stripped:$WORK/classes" DecoderSpike --one-frame "$SONG"
done
