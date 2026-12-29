#!/usr/bin/env bash
#
# 用法：release-notes.sh <标签> <输出目录>
#
# 写出 <输出目录>/title.txt（发布标题）与 <输出目录>/notes.md（发布说明），由 .github/workflows/release.yml 使用。
#
#   - docs/releases/<标签>.md 存在就用它：第一行若是「# 标题」，这一行作发布标题，其余是说明。
#   - 不存在，就从上一个标签以来的提交标题生成：按 feat / fix / 其余改进 分三节，
#     合并提交和 docs、test、chore 不列。
#
# 可以在本地直接运行来预览，例如：bash .github/scripts/release-notes.sh v1.3.0 /tmp/release
set -euo pipefail

tag=$1
out=$2
curated="docs/releases/$tag.md"

mkdir -p "$out"
printf '%s\n' "$tag" > "$out/title.txt"

if [ -f "$curated" ]; then
    first=$(head -n 1 "$curated")
    if [[ $first == '# '* ]]; then
        printf '%s\n' "${first#\# }" > "$out/title.txt"
        tail -n +2 "$curated" > "$out/notes.md"
    else
        cp "$curated" "$out/notes.md"
    fi
    exit 0
fi

# 这个标签之前最近的一个标签；第一次发布时没有，就列出全部历史
previous=$(git describe --tags --abbrev=0 "$tag^" 2>/dev/null || true)
range=${previous:+$previous..}$tag

# section <小节标题> <提交类型的正则>
section() {
    local lines
    lines=$(git log --no-merges --reverse --format=%s "$range" | sed -nE "s/^($2)(\([^)]*\))?!?: /- /p")
    if [ -n "$lines" ]; then
        printf '## %s\n\n%s\n\n' "$1" "$lines"
    fi
}

{
    section 'New Features' 'feat'
    section 'Bug Fixes' 'fix'
    section 'Improvements' 'perf|refactor|build'
    if [ -n "$previous" ] && [ -n "${GITHUB_REPOSITORY:-}" ]; then
        echo "**Full Changelog**: https://github.com/$GITHUB_REPOSITORY/compare/$previous...$tag"
    fi
} > "$out/notes.md"
