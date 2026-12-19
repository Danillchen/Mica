#!/usr/bin/env bash
# Offline Kotlin/JUnit tests for Android-independent client UI state. See TEST_UI_CORE.md.
set -euo pipefail

groups=(VoicePreviewPlayback PollDraft ConversationPollDraftStore ConversationPhotoViewerOpen PhotoOrientation AttachmentPickerRequest AttachmentReplacement AttachmentSheetSession AdjacentChatPin PhotoAlbumIdentity StickerPickerNavigation StickerPaging EmojiPickerHeight DownloadedFilePresence MimpUpdatePartFiles MimpUpdatePackagePolicy PhotoViewportGeometry MediaSwipeDismissPolicy PendingMediaAutoplay PendingPollVote ComposerTextChange ComposerEmojiInsertion ComposerStyleClear FullMessageClipboard ChatSwipeReveal AttachmentPreparationBatch StickerTagQuery ChatListQuery ConversationCalendar DeliveryScheduleDeadline DeliveryDialogDraft TimelineEndControl TimelineAutoFollow TimelineMessageJump OlderHistoryAction LocalMessageSearch MessageLookupResults ConversationSelection ForwardRecipientSelection MessagePinIntent ReactionActionScope ConversationEditTarget ReplyTargetIntent DeletedMessagePreview AttachmentExportRequest OutgoingAttachmentRemovalLabel DeletedArchiveTimeline DeletedMessageArchive DeletedAttachmentFiles CompletedPhotoOriginals CompletedPlaybackOriginals)
die() { printf '%s\n' "$*" >&2; exit 2; }

check_only=false
case "${1:-}" in
    --list)
        (( $# == 1 )) || die "Use --list on its own."
        printf '%s\n' "${groups[@]}"
        exit 0
        ;;
    --help|-h)
        echo "Usage: $0 [--list | --check | GROUP [GROUP ...]]"
        exit 0
        ;;
    --check)
        (( $# == 1 )) || die "Use --check on its own."
        check_only=true
        shift
        ;;
esac

if (( $# > 0 )); then
    requested=()
    for arg in "$@"; do
        valid=false
        for group in "${groups[@]}"; do
            if [[ $group == "$arg" ]]; then valid=true; break; fi
        done
        "$valid" || die "Unknown group: $arg. Run with --list."
        for group in "${requested[@]:-}"; do
            [[ $group != "$arg" ]] || die "Duplicate group: $arg."
        done
        requested+=("$arg")
    done
    groups=("${requested[@]}")
fi

java=java
if [[ -n ${JAVA_HOME:-} ]]; then java="$JAVA_HOME/bin/java"; fi
command -v "$java" >/dev/null || die "Java not found. Set JAVA_HOME to JDK 17+."
java_version=$("$java" -version 2>&1) || die "Could not run Java. Set JAVA_HOME to JDK 17+."
if [[ $java_version =~ version[[:space:]]+\"1\.([0-9]+) ]]; then
    java_major=${BASH_REMATCH[1]}
elif [[ $java_version =~ version[[:space:]]+\"([0-9]+) ]]; then
    java_major=${BASH_REMATCH[1]}
else
    die "Could not read the Java version. Use a JDK 17+ distribution."
fi
(( java_major >= 17 )) || die "Java $java_major is too old. Use JDK 17+."
src="$(cd "$(dirname "$0")" && pwd)/app/src"

# Prefer an explicit, flat dependency directory. Otherwise reuse an existing build cache.
# Use fully specified artifacts rather than allowing unrelated jars on the classpath.
jar() {
    local group=$1 artifact=$2 version=$3 file="$2-$3.jar" path
    if [[ -n ${MIMP_JVM_LIBS:-} ]]; then
        path="$MIMP_JVM_LIBS/$file"
        if [[ -f $path && -r $path && -s $path ]]; then printf '%s' "$path"; return; fi
        return 1
    fi
    if [[ -n ${HOME:-} ]]; then
        path="$HOME/.m2/repository/${group//./\/}/$artifact/$version/$file"
        if [[ -f $path && -r $path && -s $path ]]; then printf '%s' "$path"; return; fi
    fi
    local gradle_home=${GRADLE_USER_HOME:-${HOME:+$HOME/.gradle}}
    [[ -n $gradle_home ]] || return 1
    for path in "$gradle_home/caches/modules-2/files-2.1/$group/$artifact/$version/"*/"$file"; do
        if [[ -f $path && -r $path && -s $path ]]; then printf '%s' "$path"; return; fi
    done
    return 1
}

k=2.1.21
runtime_cp=
compiler_cp=
missing=()
dependency_count=0
while read -r scope group artifact version; do
    dependency_count=$((dependency_count + 1))
    if dependency=$(jar "$group" "$artifact" "$version"); then
        case "$scope" in
            runtime|both) runtime_cp="${runtime_cp:+$runtime_cp:}$dependency" ;;
        esac
        case "$scope" in
            compiler|both) compiler_cp="${compiler_cp:+$compiler_cp:}$dependency" ;;
        esac
    else
        missing+=("$group:$artifact:$version")
    fi
done <<EOF
both org.jetbrains.kotlin kotlin-stdlib $k
runtime junit junit 4.13.2
runtime org.hamcrest hamcrest-core 1.3
compiler org.jetbrains.kotlin kotlin-compiler-embeddable $k
compiler org.jetbrains.kotlin kotlin-script-runtime $k
compiler org.jetbrains.kotlin kotlin-daemon-embeddable $k
compiler org.jetbrains.kotlin kotlin-reflect 1.6.10
compiler org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.8.0
compiler org.jetbrains.intellij.deps trove4j 1.0.20200330
compiler org.jetbrains annotations 13.0
EOF
if [[ -n ${missing[0]:-} ]]; then
    printf 'Missing offline dependencies:\n' >&2
    printf '  %s\n' "${missing[@]}" >&2
    die "See android/TEST_UI_CORE.md for local cache and MIMP_JVM_LIBS setup."
fi

sources=()
classes=()
add_source() {
    local path=$1 present
    for present in "${sources[@]:-}"; do
        [[ $present != "$path" ]] || return 0
    done
    sources+=("$path")
}
for group in "${groups[@]}"; do
    add_source "$src/main/kotlin/mica/android/$group.kt"
    add_source "$src/test/kotlin/mica/android/${group}Test.kt"
    if [[ $group == VoicePreviewPlayback ]]; then
        add_source "$src/main/kotlin/mica/android/PendingMediaAutoplay.kt"
    elif [[ $group == AttachmentReplacement ]]; then
        add_source "$src/main/kotlin/mica/android/AttachmentPickerRequest.kt"
    elif [[ $group == ComposerEmojiInsertion ]]; then
        add_source "$src/main/kotlin/mica/android/ComposerTextChange.kt"
    elif [[ $group == ConversationPhotoViewerOpen ]]; then
        add_source "$src/main/kotlin/mica/android/PhotoAlbumIdentity.kt"
    elif [[ $group == ConversationPollDraftStore ]]; then
        add_source "$src/main/kotlin/mica/android/PollDraft.kt"
    elif [[ $group == DeliveryDialogDraft ]]; then
        add_source "$src/main/kotlin/mica/android/DeliveryScheduleDeadline.kt"
    elif [[ $group == DeletedAttachmentFiles || $group == MimpUpdatePartFiles || $group == MimpUpdatePackagePolicy ]]; then
        add_source "$src/test/kotlin/mica/android/TestSymbolicLinks.kt"
    fi
    classes+=("mica.android.${group}Test")
done
for source in "${sources[@]}"; do
    [[ -f $source && -r $source ]] || die "Missing or unreadable test source: $source"
done

if "$check_only"; then
    printf 'Offline prerequisites found: Java %s, %s JARs, %s test groups. Tests not run.\n' \
        "$java_major" "$dependency_count" "${#groups[@]}"
    exit 0
fi

out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
"$java" -cp "$compiler_cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 17 -cp "$runtime_cp" -d "$out" "${sources[@]}"
"$java" -cp "$out:$runtime_cp" org.junit.runner.JUnitCore "${classes[@]}"
