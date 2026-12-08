#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
ndk="${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to Android NDK r28c}"
llvm="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
api=26 arch=aarch64-linux-android
work="$root/.engine"
rm -rf -- "$work"
mkdir -p "$work/aria2" "$work/openssl" "$work/prefix"
cd "$work"
# Pin OpenSSL to a Git commit and verify the aria2 release archive.
fetch(){ curl -fL --proto '=https' --retry 3 "$1" | tar -xz --strip-components=1 -C "$2"; }
fetch https://codeload.github.com/openssl/openssl/tar.gz/286ddeaac037533bbdce65b3c689e3f7ffebf0f6 openssl
curl -fL --proto '=https' --retry 3 https://github.com/aria2/aria2/releases/download/release-1.37.0/aria2-1.37.0.tar.xz -o aria2.tar.xz
echo '60a420ad7085eb616cb6e2bdf0a7206d68ff3d37fb5a956dc44242eb2f79b66b  aria2.tar.xz' | sha256sum -c -
tar -xJf aria2.tar.xz --strip-components=1 -C aria2
export ANDROID_NDK_ROOT="$ndk" PATH="$llvm:$PATH"
jobs="${JOBS:-$(nproc)}"
(
  cd openssl
  # Compile the legacy provider into libcrypto; Android has no external OpenSSL module to load.
  ./Configure android-arm64 -D__ANDROID_API__="$api" no-shared no-module no-tests --prefix="$work/prefix" --libdir=lib
  make -j"$jobs" build_libs
  make install_dev
)
cd aria2
export CC="${arch}${api}-clang" CXX="${arch}${api}-clang++" AR=llvm-ar RANLIB=llvm-ranlib
export PKG_CONFIG_LIBDIR="$work/prefix/lib/pkgconfig" PKG_CONFIG_PATH=
export CFLAGS="-O2 -fPIE -ffunction-sections -fdata-sections"
export CXXFLAGS="$CFLAGS -std=c++17"
export LDFLAGS="-static-libstdc++ -pie -Wl,--gc-sections -Wl,-z,max-page-size=16384"
./configure --host="$arch" --with-openssl --without-gnutls --without-libnettle --without-libgmp \
  --without-libcares --without-libxml2 --without-libexpat --without-sqlite3 --disable-nls --enable-bittorrent
grep -q '^#define ENABLE_BITTORRENT 1' config.h
grep -q '^#define HAVE_OPENSSL 1' config.h
make -j"$jobs"
# Inspect the unstripped executable, not just the OpenSSL static archive.
if ! llvm-nm --defined-only src/aria2c | awk '$NF == "ossl_legacy_provider_init" { found=1 } END { exit !found }'; then
  echo "OpenSSL legacy provider was not linked into aria2" >&2
  exit 1
fi
install -D -m 755 src/aria2c "$root/app/src/main/jniLibs/arm64-v8a/libaria2c.so"
bin="$root/app/src/main/jniLibs/arm64-v8a/libaria2c.so"
llvm-strip --strip-unneeded "$bin"
llvm-readelf -h "$bin" | grep -q AArch64
llvm-readelf -l "$bin" | grep -q '0x4000'
if llvm-readelf -d "$bin" | grep -E 'NEEDED.*(ssl|crypto|c\+\+_shared)'; then
  echo "Engine has an unbundled dependency" >&2; exit 1
fi
licenses="$root/app/src/main/assets/licenses"
mkdir -p "$licenses"
cp COPYING "$licenses/aria2-COPYING"
cp "$work/openssl/LICENSE.txt" "$licenses/OpenSSL-LICENSE.txt"
