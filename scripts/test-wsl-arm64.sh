#!/usr/bin/env bash
# Runs the :luakt JVM unit tests on a Linux arm64 JVM under qemu-user.
#
# Prerequisites (Fedora in WSL):
#   qemu-user-static-aarch64, gcc-aarch64-linux-gnu, gcc-c++-aarch64-linux-gnu,
#   sysroot-aarch64-fc46-glibc, sysroot-aarch64-fc46-libstdc++
#   and an arm64 JDK 21 at $ARM64_JAVA_HOME (default: ~/arm64-jdk).
#
# Run through ':luakt:testArm64Qemu', which prepares the classpath first. When
# invoking this script directly, run ':luakt:prepareArm64QemuTest' beforehand.
# Override QEMU_SYSROOT, ARM64_JAVA_HOME or LUAKT_ARM64_BUILD_DIR as needed.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NATIVE_SRC="$REPO_ROOT/luakt/src/main/cpp"
BUILD_DIR="${LUAKT_ARM64_BUILD_DIR:-$HOME/luakt-build-arm64}"
CLASSPATH_DIR="$REPO_ROOT/luakt/build/arm64-qemu/classpath"
ARM64_JAVA_HOME="${ARM64_JAVA_HOME:-$HOME/arm64-jdk}"
QEMU_SYSROOT="${QEMU_SYSROOT:-/usr/aarch64-redhat-linux/sys-root/fc46}"

if [[ ! -d "$CLASSPATH_DIR" ]]; then
    echo "Missing $CLASSPATH_DIR; run '.\\gradlew.bat :luakt:prepareArm64QemuTest' first." >&2
    exit 1
fi

if [[ ! -x "$ARM64_JAVA_HOME/bin/java" ]]; then
    echo "Missing arm64 JDK at $ARM64_JAVA_HOME (set ARM64_JAVA_HOME)." >&2
    exit 1
fi

ARCH_PREFIX=aarch64-linux-gnu
CROSS_GCC="${ARCH_PREFIX}-gcc"
CROSS_GXX="${ARCH_PREFIX}-g++"
for tool in "$CROSS_GCC" "$CROSS_GXX" qemu-aarch64-static cmake; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "Missing required tool: $tool" >&2
        exit 1
    fi
done

if [[ ! -e "$QEMU_SYSROOT/usr/lib64/libstdc++.so" ]]; then
    echo "Missing $QEMU_SYSROOT/usr/lib64/libstdc++.so; create it with:" >&2
    echo "  sudo ln -s libstdc++.so.6 $QEMU_SYSROOT/usr/lib64/libstdc++.so" >&2
    exit 1
fi

# Fedora's cross sysroot does not add the libstdc++ include dir by default.
CXX_VER_DIR="$(find "$QEMU_SYSROOT/usr/include/c++" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
CXX_TARGET_DIR="$(find "$CXX_VER_DIR" -mindepth 1 -maxdepth 1 -type d -name '*linux*' | head -n 1)"

export JAVA_HOME="$ARM64_JAVA_HOME"
export LDFLAGS="-Wl,-rpath-link,$QEMU_SYSROOT/usr/lib64"
export CXXFLAGS="-isystem $CXX_VER_DIR -isystem $CXX_TARGET_DIR -DLLONG_MAX=__LONG_LONG_MAX__ '-DLLONG_MIN=(-__LONG_LONG_MAX__-1LL)' '-DULLONG_MAX=(__LONG_LONG_MAX__*2ULL+1ULL)'"

rm -rf "$BUILD_DIR"
cmake -S "$NATIVE_SRC" -B "$BUILD_DIR" -G "Unix Makefiles" \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_COMPILER="$CROSS_GCC" \
    -DCMAKE_CXX_COMPILER="$CROSS_GXX" \
    -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-rpath-link,$QEMU_SYSROOT/usr/lib64" >/dev/null
cmake --build "$BUILD_DIR" -j"$(nproc)" >/dev/null

CLASSPATH=""
for jar in "$CLASSPATH_DIR"/*.jar; do
    CLASSPATH="$CLASSPATH:$jar"
done
CLASSPATH="${CLASSPATH#:}:$CLASSPATH_DIR/test-classes"

TESTS="$(cd "$CLASSPATH_DIR/test-classes" && find . -name '*Test.class' ! -name '*$*' \
    | sed 's#^\./##; s#/#.#g; s#\.class$##' | sort | paste -sd' ' -)"
if [[ -z "$TESTS" ]]; then
    echo "No test classes found in $CLASSPATH_DIR/test-classes" >&2
    exit 1
fi

echo "== luakt unit tests on arm64 qemu =="
echo "native: $BUILD_DIR/libluakt.so"
echo "tests: $TESTS"
qemu-aarch64-static -L "$QEMU_SYSROOT" "$ARM64_JAVA_HOME/bin/java" \
    -Djava.library.path="$BUILD_DIR" \
    -cp "$CLASSPATH" \
    org.junit.runner.JUnitCore $TESTS
