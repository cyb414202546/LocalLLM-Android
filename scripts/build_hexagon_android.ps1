# Build llama.cpp with the Hexagon HTP backend and copy the Android/DSP libraries into the app.
# Requires Docker Desktop. The image is Qualcomm's snapdragon-toolchain, which contains the NDK and Hexagon SDK.
param(
    [string]$Serial = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$src = Join-Path $root "third_party\llama.cpp"
$jni = Join-Path $root "app\src\main\jniLibs\arm64-v8a"
New-Item -ItemType Directory -Force -Path $jni | Out-Null

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw "Docker is not installed. Hexagon skels cannot be compiled on stock Windows without the Snapdragon toolchain image."
}

if (-not (Test-Path $src)) {
    git clone --depth 1 https://github.com/ggml-org/llama.cpp.git $src
}

docker run --rm --platform linux/amd64 `
    -v "${src}:/workspace" `
    -w /workspace `
    ghcr.io/snapdragon-toolchain/arm64-android:v0.8 `
    bash -lc "cp docs/backend/snapdragon/CMakeUserPresets.json . && cmake --preset arm64-android-snapdragon-release -B build-snapdragon && cmake --build build-snapdragon -j && cmake --install build-snapdragon --prefix pkg-android/llama.cpp"

$lib = Join-Path $src "pkg-android\llama.cpp\lib"
$needed = @(
    "libggml-base.so",
    "libggml-cpu.so",
    "libggml-hexagon.so",
    "libggml.so",
    "libllama.so",
    "libggml-htp-v73.so"
)
foreach ($name in $needed) {
    Copy-Item (Join-Path $lib $name) (Join-Path $jni $name) -Force
}

$install = (Join-Path $src "pkg-android\llama.cpp") -replace '\\', '/'
$ndkCmake = Join-Path $env:LOCALAPPDATA "Android\Sdk\cmake"
Push-Location $root
cmake -S app/src/main/cpp -B app/src/main/cpp/build-jni `
    -DANDROID_ABI=arm64-v8a `
    -DANDROID_PLATFORM=android-28 `
    -DCMAKE_TOOLCHAIN_FILE="$env:LOCALAPPDATA/Android/Sdk/ndk/28.2.13676358/build/cmake/android.toolchain.cmake" `
    -DLLAMA_INSTALL_DIR="$install" `
    -DLLAMA_SRC_DIR="$($src -replace '\\','/')"
cmake --build app/src/main/cpp/build-jni --config Release
Pop-Location
Copy-Item "app\src\main\cpp\build-jni\libllama_jni.so" (Join-Path $jni "libllama_jni.so") -Force

if ($Serial) {
    $adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
    & $adb -s $Serial push (Join-Path $lib "llama-cli") /data/local/tmp/llama-cli
}

Write-Host "Hexagon libraries are in $jni. Rebuild the Android app."
