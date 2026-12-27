#!/usr/bin/env bash
# Builds Meta's Hey Muse detector for the glasses: app/src/main/jniLibs/arm64-v8a/libmuse_wakeword.so, plus ww-run in
# the work directory for checks. Follows linux/wakeword/build.sh of the SDK, with the Android NDK.
# Usage: MUSE_SDK=<muse-gadget-sdk checkout> build-wakeword.sh <work directory>
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
sdk="${MUSE_SDK:?path to a muse-gadget-sdk checkout}"; ww="$sdk/esp32/components/muse_wakeword"
mkdir -p "${1:?work directory}"; work="$(cd "$1" && pwd)"
ndk="${ANDROID_NDK:-$HOME/Library/Android/sdk/ndk/27.1.12297006}"
bin="$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)"
cc="$bin/aarch64-linux-android34-clang"

# The archives and hashes are the ones Meta's build.sh pins.
sed -n '/^ARCHIVES=(/,/^)/p' "$sdk/linux/wakeword/build.sh" | grep -o '"[^"]*"' | tr -d '"' > "$work/archives.txt"
src="$(mktemp -d "$work/src.XXXX")"; obj="$(mktemp -d "$work/obj.XXXX")"
while IFS='|' read -r name version file sha; do
  [ -f "$work/$file" ] || curl -fsSL --retry 3 --proto '=https' -o "$work/$file" \
    "https://components-file.espressif.com/components/$name/$version/$file"
  echo "$sha  $work/$file" | shasum -a 256 -c - >/dev/null || { rm "$work/$file"; echo "$file: wrong SHA-256" >&2; exit 1; }
  mkdir "$src/${name#*/}"; unzip -q "$work/$file" -d "$src/${name#*/}"
done < "$work/archives.txt"
et="$src/executorch"; nn="$src/esp-nn"; mf="$src/esp-micro-speech-features"

base="-O2 -fPIC -ffunction-sections -fdata-sections -fvisibility=hidden -DNDEBUG -w"
c="$base -std=c11"; cxx="$base -std=c++17 -fno-exceptions -fno-rtti -fno-threadsafe-statics"
def="-DC10_USING_CUSTOM_GENERATED_MACROS -DET_USE_BUILTIN_FUNCTION_NAME=0 -DFLATBUFFERS_MAX_ALIGNMENT=1024 -DET_ENABLE_PROGRAM_VERIFICATION=1 -DET_LOG_ENABLED=0 -DET_MIN_LOG_LEVEL=Error"
iet="-I$et/include -I$et/priv_include"; inn="-I$nn/include -I$nn/src/common"
jobs="$work/jobs.txt"; : > "$jobs"
add() { local tool=$1 file=$2; shift 2; echo "$tool $* -c $file -o $obj/$(wc -l < "$jobs" | tr -d ' ')-$(basename "$file").o" >> "$jobs"; }
for f in $(sed -n '/^set(ET_CORE_SRCS/,/^)/p; /^set(ET_ESPNN_SRCS/,/^)/p' "$et/et_generated.cmake" | grep -o '"src/[^"]*"' | tr -d '"'); do
  add "$cc++" "$et/$f" $cxx -I"$ww/host" $iet $inn $def
done
add "$cc++" "$ww/host/et_pal.cpp" $cxx $iet $def
for f in "$nn"/src/*/*_ansi.c "$nn"/src/convolution/esp_nn_{conv,depthwise_conv}_opt.c "$nn"/src/softmax/esp_nn_softmax_opt.c "$nn"/src/common/esp_nn_multicore.c; do
  add "$cc" "$f" $c -I"$ww/host" $inn -DCONFIG_NN_OPTIMIZED=1
done
for f in "$mf"/src/*.c; do add "$cc" "$f" $c -I"$mf/include" -I"$mf/src"; done
add "$cc" "$ww/ww_frontend.c" $c -I"$ww" -I"$ww/include" -I"$mf/include" -ffp-contract=off
add "$cc" "$ww/ww_detector.c" $c -I"$ww" -I"$ww/include"
add "$cc++" "$ww/ww_runner_espnn.cpp" $cxx -I"$ww" -I"$ww/include" $iet $def
pte="$ww/models/hey_muse.pte"
sed -e "s|@HEY_MUSE_PTE_PATH@|$pte|" -e "s|@HEY_MUSE_PTE_LEN@|$(wc -c < "$pte" | tr -d ' ')|" "$ww/hey_muse_pte.S.in" > "$obj/hey_muse_pte.S"
add "$cc" "$obj/hey_muse_pte.S" $base
add "$cc" "$here/app/src/main/jni/wakeword_jni.c" $c -I"$ww/include"
xargs -P 6 -S 16384 -I{} sh -c '{}' < "$jobs"

link="-static-libstdc++ -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,-z,defs -Wl,-z,noexecstack"
out="$here/app/src/main/jniLibs/arm64-v8a"; mkdir -p "$out"
echo '{ global: Java_dev_aurapilot_*; local: *; };' > "$obj/exports.map"
"$cc++" -shared -o "$out/libmuse_wakeword.so" "$obj"/*.o $link -Wl,--version-script="$obj/exports.map" -lm
"$bin/llvm-strip" --strip-unneeded "$out/libmuse_wakeword.so"
rm "$obj"/*wakeword_jni.c.o
"$cc" $c -I"$ww/include" -c "$sdk/linux/wakeword/tools/ww_run.c" -o "$obj/ww_run.o"
"$cc++" -o "$work/ww-run" "$obj"/*.o -static-libstdc++ -Wl,--gc-sections -lm
cp "$ww/models/ATTRIBUTION.md" "$here/WAKEWORD-ATTRIBUTION.md"
echo "compiled $(wc -l < "$jobs") files: $(wc -c < "$out/libmuse_wakeword.so") bytes"
