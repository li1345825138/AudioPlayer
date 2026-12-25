#!/usr/bin/env bash
#
# AudioPlayer 编译打包脚本
#
# 每次都是"清空重建"：先删掉旧包、中间产物和预览图，再从零编译打包，
# 保证产物里不会有任何历史残留（上一版 jar 里就混进过早已删除的 ui/、production/、test/ 代码）。
#
# 用法：
#   ./build.sh              清空重建 -> 跑断言 -> 打 jar -> 清理中间产物
#   ./build.sh --no-test    跳过断言，只编译打包
#   ./build.sh --help
#
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$PROJECT_DIR"

SRC_DIR="src"
TEST_DIR="test"
OUT_DIR="out"
TEST_OUT_DIR="test-out"
TOOLS_OUT_DIR="tools-out"
RENDER_DIR="prototype/render"
JAR_NAME="AudioPlayer.jar"
MAIN_CLASS="AudioPlayerGUI"

usage() {
    sed -n '3,11p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

RUN_TESTS=1
while [ $# -gt 0 ]; do
    case "$1" in
        --no-test) RUN_TESTS=0 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "未知参数：$1" >&2; usage >&2; exit 2 ;;
    esac
    shift
done

# Git Bash / MSYS 下跑的是 Windows 的 java，classpath 分隔符是分号
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) PATH_SEP=';' ;;
    *) PATH_SEP=':' ;;
esac

for tool in javac jar; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "找不到 $tool：请先装 JDK，并把它的 bin 目录加进 PATH" >&2
        exit 1
    fi
done

echo "==> 清空旧包、中间产物与预览图"
rm -rf "$OUT_DIR" "$TEST_OUT_DIR" "$TOOLS_OUT_DIR" "$RENDER_DIR" "$JAR_NAME"
mkdir -p "$OUT_DIR"

echo "==> 编译 $SRC_DIR/"
javac -encoding UTF-8 -d "$OUT_DIR" "$SRC_DIR"/*.java

if [ "$RUN_TESTS" -eq 1 ]; then
    echo "==> 编译并运行断言测试"
    mkdir -p "$TEST_OUT_DIR"
    javac -encoding UTF-8 -cp "$OUT_DIR" -d "$TEST_OUT_DIR" "$TEST_DIR"/*.java
    for suite in PlaybackModelTest PlaybackSessionTest MusicLibraryTest PaintDifferentialTest WavFrameSourceTest; do
        if ! java -cp "${OUT_DIR}${PATH_SEP}${TEST_OUT_DIR}" "$suite"; then
            echo "断言失败，中止打包。中间产物留在 $OUT_DIR/ 与 $TEST_OUT_DIR/ 便于排查。" >&2
            exit 1
        fi
    done
else
    echo "==> 跳过断言测试（--no-test）"
fi

echo "==> 打包 $JAR_NAME"
jar --create --file "$JAR_NAME" --main-class "$MAIN_CLASS" -C "$OUT_DIR" .

echo "==> 校验包内容"
entries="$(jar --list --file "$JAR_NAME")"

if ! printf '%s\n' "$entries" | grep -qx "${MAIN_CLASS}.class"; then
    echo "包里没有 ${MAIN_CLASS}.class，主类位置不对" >&2
    exit 1
fi

# 历史坑：从带残留的输出目录打出来的包，会混进早已删除的代码
if printf '%s\n' "$entries" | grep -E '^(production|ui|test|tools)/' >/dev/null; then
    echo "包里混进了非 $SRC_DIR/ 的内容：" >&2
    printf '%s\n' "$entries" | grep -E '^(production|ui|test|tools)/' >&2
    exit 1
fi

manifest_dir="$(mktemp -d)"
trap 'rm -rf "$manifest_dir"' EXIT
( cd "$manifest_dir" && jar --extract --file "${PROJECT_DIR}/${JAR_NAME}" META-INF/MANIFEST.MF >/dev/null )
if ! grep -q "^Main-Class: ${MAIN_CLASS}" "$manifest_dir/META-INF/MANIFEST.MF"; then
    echo "清单里没有 Main-Class: ${MAIN_CLASS}" >&2
    exit 1
fi

echo "==> 清理中间产物"
rm -rf "$OUT_DIR" "$TEST_OUT_DIR" "$TOOLS_OUT_DIR"

entry_count="$(printf '%s\n' "$entries" | grep -c '\.class$')"
jar_bytes="$(wc -c < "$JAR_NAME" | tr -d ' ')"

echo
echo "完成：${PROJECT_DIR}/${JAR_NAME}"
echo "      ${entry_count} 个 class 条目，${jar_bytes} 字节"
echo "运行：java -jar ${JAR_NAME}"
echo "      需要 JRE 25+，且 songs/ 目录与 jar 放在一起"
echo "提示：预览图已随中间产物一起清掉，需要时按下面四步重新生成"
echo "      javac -encoding UTF-8 -d out src/*.java"
echo "      javac -encoding UTF-8 -cp out -d test-out test/*.java"
echo "      javac -encoding UTF-8 -cp \"out${PATH_SEP}test-out\" -d tools-out tools/*.java"
echo "      java -cp \"out${PATH_SEP}test-out${PATH_SEP}tools-out\" PreviewRenderer prototype/render"
echo "      要渲染「播放中」就得把播放会话驱到播放中，所以工具借用了 test/ 里的引擎替身"
echo "提示：PaintDifferentialTest 要建窗口量真实几何，无图形环境的机器上会失败"
echo "      ./build.sh --no-test 可跳过断言，只编译打包"
