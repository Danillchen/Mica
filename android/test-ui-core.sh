#!/usr/bin/env bash
# Offline Kotlin/JUnit tests for Android-independent client UI state. See TEST_UI_CORE.md.
set -euo pipefail

groups=(VoicePreviewPlayback PollDraft PhotoOrientation AttachmentPickerRequest AttachmentSheetSession AdjacentChatPin PhotoAlbumIdentity StickerPickerNavigation PhotoViewportGeometry PendingPollVote ComposerTextChange)
die() { printf '%s\n' "$*" >&2; exit 2; }

case "${1:-}" in
    --list) printf '%s\n' "${groups[@]}"; exit 0 ;;
    --help|-h) echo "Usage: $0 [--list | GROUP]"; exit 0 ;;
esac
(( $# <= 1 )) || die "Expected at most one group. Run with --list to see all groups."
if (( $# == 1 )); then
    valid=false
    for group in "${groups[@]}"; do [[ $group == "$1" ]] && valid=true; done
    "$valid" || die "Unknown group: $1. Run with --list."
    groups=("$1")
fi

java=java
if [[ -n ${JAVA_HOME:-} ]]; then java="$JAVA_HOME/bin/java"; fi
command -v "$java" >/dev/null || die "Java not found. Set JAVA_HOME to JDK 17+."
src="$(cd "$(dirname "$0")" && pwd)/app/src"

# Prefer an explicit, flat dependency directory. Otherwise reuse an existing build cache.
# Use fully specified artifacts rather than allowing unrelated jars on the classpath.
jar() {
    local group=$1 artifact=$2 version=$3 file="$2-$3.jar" path
    if [[ -n ${MIMP_JVM_LIBS:-} ]]; then
        path="$MIMP_JVM_LIBS/$file"
        [[ -s $path ]] || die "Missing $file under MIMP_JVM_LIBS. See android/TEST_UI_CORE.md."
        printf '%s' "$path"; return
    fi
    for path in "${HOME}/.m2/repository/${group//./\/}/$artifact/$version/$file" \
                "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/$group/$artifact/$version/"*/"$file"; do
        if [[ -s $path ]]; then printf '%s' "$path"; return; fi
    done
    die "Offline cache missing $group:$artifact:$version. See android/TEST_UI_CORE.md."
}

k=2.1.21
stdlib=$(jar org.jetbrains.kotlin kotlin-stdlib "$k")
junit=$(jar junit junit 4.13.2)
hamcrest=$(jar org.hamcrest hamcrest-core 1.3)
runtime_cp="$stdlib:$junit:$hamcrest"
compiler_cp=$stdlib
while read -r group artifact version; do
    dependency=$(jar "$group" "$artifact" "$version")
    compiler_cp="$compiler_cp:$dependency"
done <<EOF
org.jetbrains.kotlin kotlin-compiler-embeddable $k
org.jetbrains.kotlin kotlin-script-runtime $k
org.jetbrains.kotlin kotlin-daemon-embeddable $k
org.jetbrains.kotlin kotlin-reflect 1.6.10
org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.8.0
org.jetbrains.intellij.deps trove4j 1.0.20200330
org.jetbrains annotations 13.0
EOF

sources=()
classes=()
for group in "${groups[@]}"; do
    sources+=("$src/main/kotlin/mica/android/$group.kt" "$src/test/kotlin/mica/android/${group}Test.kt")
    classes+=("mica.android.${group}Test")
done

out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
"$java" -cp "$compiler_cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 17 -cp "$runtime_cp" -d "$out" "${sources[@]}"
"$java" -cp "$out:$runtime_cp" org.junit.runner.JUnitCore "${classes[@]}"
