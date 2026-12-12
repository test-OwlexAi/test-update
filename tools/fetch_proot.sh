#!/usr/bin/env bash
# Puts proot (the tool that runs the app's Linux environment without root) into the app's
# native libraries, from Termux's package repository, before Gradle builds the APK.
#
# Android only lets an app run programs from its native library folder, and only files
# named lib*.so are installed there, so the files are renamed:
#   libproot.so         the proot program
#   libproot-loader.so  proot's loader, which starts the Linux programs
#   libtalloc.so, libandroid-shmem.so  the libraries proot needs
# proot asks for "libtalloc.so.2" by name; patchelf points it at "libtalloc.so".
#
# Needs: curl, ar, tar with xz, patchelf, git, python3, make and the Android NDK. Run from the
# repository root.
set -euo pipefail

REPO="https://packages.termux.dev/apt/termux-main"
# The Termux proot release the app builds on.
PROOT_TAG="v5.1.107.104"
OUT="app/src/main/jniLibs/arm64-v8a"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

curl -fsSL "$REPO/dists/stable/main/binary-aarch64/Packages" -o "$WORK/Packages"

# The current .deb of a package, from the repository's index.
deb_of() {
    awk -v pkg="$1" '
        /^Package: / { name = $2 }
        /^Filename: / && name == pkg { print $2; exit }
    ' "$WORK/Packages"
}

extract() {
    local name="$1" file
    file="$(deb_of "$name")"
    [ -n "$file" ] || { echo "Package $name not found in the Termux index" >&2; exit 1; }
    echo "Fetching $file"
    mkdir -p "$WORK/$name"
    curl -fsSL "$REPO/$file" -o "$WORK/$name.deb"
    (cd "$WORK/$name" && ar x "../$name.deb" && tar -xf data.tar.*)
}

extract libtalloc
extract libandroid-shmem

PREFIX="data/data/com.termux/files/usr"

# proot itself is built from Termux's source with the app's isolation extension
# (tools/proot): each Linux only sees and signals its own processes, only reaches its own
# local ports, and cannot reach the phone's private networks.
mkdir -p "$OUT"
NDK="${ANDROID_NDK:-$ANDROID_HOME/ndk/30.0.16248370}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$TC/aarch64-linux-android24-clang" ] || { echo "NDK not found at $NDK" >&2; exit 1; }
git clone -q --depth 1 --branch "$PROOT_TAG" https://github.com/termux/proot "$WORK/proot-src"
python3 "$(dirname "$0")/proot/patch.py" "$WORK/proot-src"
mkdir -p "$WORK/link"
ln -s "$(find "$WORK/libtalloc/$PREFIX/lib" -name 'libtalloc.so.*' -type f | head -n 1)" "$WORK/link/libtalloc.so"
ln -s "$WORK/libandroid-shmem/$PREFIX/lib/libandroid-shmem.so" "$WORK/link/libandroid-shmem.so"
(
    cd "$WORK/proot-src/src"
    export CC="$TC/aarch64-linux-android24-clang" LD="$TC/aarch64-linux-android24-clang"
    export STRIP="$TC/llvm-strip" OBJCOPY="$TC/llvm-objcopy" OBJDUMP="$TC/llvm-objdump"
    export CPPFLAGS="-DARG_MAX=131072 -DVERSION=\\\"${PROOT_TAG#v}-owlex\\\" -I$WORK/libtalloc/$PREFIX/include -I$WORK/libandroid-shmem/$PREFIX/include"
    # Upstream files lean on headers newer clang no longer assumes.
    export CFLAGS="-Wno-error=implicit-function-declaration -Wno-error=int-conversion -Wno-error=incompatible-pointer-types"
    export LDFLAGS="-L$WORK/link"
    export PROOT_UNBUNDLE_LOADER=/owlex/unused
    make -j"$(nproc)" PROOT_WITH_LIBANDROID_SHMEM=true proot
)
"$TC/llvm-strip" -o "$OUT/libproot.so" "$WORK/proot-src/src/proot"
cp "$WORK/proot-src/src/loader/loader" "$OUT/libproot-loader.so"
talloc="$(find "$WORK/libtalloc/$PREFIX/lib" -name 'libtalloc.so.*' -type f | head -n 1)"
cp "$talloc" "$OUT/libtalloc.so"
cp "$WORK/libandroid-shmem/$PREFIX/lib/libandroid-shmem.so" "$OUT/libandroid-shmem.so"

patchelf --replace-needed libtalloc.so.2 libtalloc.so "$OUT/libproot.so"
patchelf --set-soname libtalloc.so "$OUT/libtalloc.so"
for f in libproot.so libtalloc.so libandroid-shmem.so; do patchelf --remove-rpath "$OUT/$f" || true; done
chmod 755 "$OUT"/libproot.so "$OUT"/libproot-loader.so

# Every library they need must be Android's own or one shipped here.
for f in libproot.so libtalloc.so libandroid-shmem.so; do
    needed="$(readelf -d "$OUT/$f" | sed -n 's/.*Shared library: \[\(.*\)\]/\1/p')"
    echo "$f needs: $(echo $needed)"
    for lib in $needed; do
        case "$lib" in
            libc.so|libdl.so|libm.so|liblog.so|libtalloc.so|libandroid-shmem.so) ;;
            *) echo "$f needs $lib, which the app does not ship" >&2; exit 1 ;;
        esac
    done
done
ls -la "$OUT"
