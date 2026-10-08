param(
    [string]$Sdk = 'C:/Users/engkh/AppData/Local/Android/sdk',
    [string]$NdkVersion = '28.2.13676358',
    [string]$Python = 'C:/Users/engkh/AppData/Local/Programs/Python/Python310/python.exe',
    [string]$OpenCvConfig,
    [switch]$SkipDependencies
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$work = (Join-Path $repo 'build/openmvs-deps').Replace('\','/')
$pins = Get-Content (Join-Path $PSScriptRoot 'openmvs/sources.json') -Raw | ConvertFrom-Json
New-Item -ItemType Directory -Force -Path $work | Out-Null
function FetchSource($spec, [string]$destination) {
    if (!(Test-Path (Join-Path $destination '.git'))) {
        git -c http.sslBackend=openssl clone $spec.url $destination
        if ($LASTEXITCODE) { throw "Cannot fetch $destination" }
    }
    git -C $destination -c http.sslBackend=openssl fetch --depth 1 origin $spec.commit
    if ($LASTEXITCODE) { throw "Cannot fetch pinned commit for $destination" }
    git -C $destination checkout --detach $spec.commit
    if ($LASTEXITCODE) { throw "Cannot select pinned commit for $destination" }
}
FetchSource $pins.openmvs (Join-Path $work 'src/openmvs')
FetchSource $pins.vcglib (Join-Path $work 'src/vcglib')
FetchSource $pins.vcpkg (Join-Path $work 'vcpkg')
& $Python (Join-Path $PSScriptRoot 'openmvs/patch_android.py') (Join-Path $work 'src/openmvs')
if ($LASTEXITCODE) { throw 'OpenMVS compatibility patch failed' }
$env:ANDROID_NDK_HOME = Join-Path $Sdk "ndk/$NdkVersion"
$env:VCPKG_DOWNLOADS = Join-Path $work 'downloads'
$env:VCPKG_DEFAULT_BINARY_CACHE = Join-Path $work 'binary-cache'
# GNU make's MSYS jobserver can stall with the host's high default concurrency.
# Use a reproducible conservative budget for dependency builds as well.
$env:VCPKG_MAX_CONCURRENCY = '2'
New-Item -ItemType Directory -Force -Path $env:VCPKG_DEFAULT_BINARY_CACHE | Out-Null
if (!$SkipDependencies) {
    & (Join-Path $work 'vcpkg/bootstrap-vcpkg.bat') -disableMetrics
    if ($LASTEXITCODE) { throw 'vcpkg bootstrap failed' }
    & (Join-Path $work 'vcpkg/vcpkg.exe') install eigen3 boost-iostreams boost-program-options boost-serialization boost-system boost-thread cgal libpng libjpeg-turbo --triplet arm64-android --host-triplet x64-windows "--overlay-ports=$PSScriptRoot/openmvs/ports" --disable-metrics
    if ($LASTEXITCODE) { throw 'Android dependency build failed' }
}
if (!$OpenCvConfig) {
    $candidate = Get-ChildItem (Join-Path $repo 'build/.cxx') -Recurse -Filter OpenCVConfig.cmake |
        Where-Object { $_.FullName -match 'arm64-v8a' } | Select-Object -First 1
    if (!$candidate) { throw 'Build the normal Flutter Android APK once to generate the OpenCV prefab config.' }
    $OpenCvConfig = $candidate.DirectoryName.Replace('\','/')
}
$cmake = Join-Path $Sdk 'cmake/3.22.1/bin/cmake.exe'
$ninja = Join-Path $Sdk 'cmake/3.22.1/bin/ninja.exe'
$out = Join-Path $work 'android-arm64'
& $cmake -S (Join-Path $PSScriptRoot 'openmvs') -B $out -G Ninja "-DCMAKE_MAKE_PROGRAM=$ninja" "-DCMAKE_TOOLCHAIN_FILE=$work/vcpkg/scripts/buildsystems/vcpkg.cmake" '-DVCPKG_TARGET_TRIPLET=arm64-android' "-DVCPKG_CHAINLOAD_TOOLCHAIN_FILE=$env:ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" '-DANDROID_ABI=arm64-v8a' '-DANDROID_PLATFORM=android-29' '-DANDROID_STL=c++_shared' '-DCMAKE_BUILD_TYPE=Release' "-DOpenCV_DIR=$OpenCvConfig" "-DOPENMVS_SOURCE=$work/src/openmvs" "-DVCG_SOURCE=$work/src/vcglib"
if ($LASTEXITCODE) { throw 'OpenMVS Android configuration failed' }
& $cmake --build $out --parallel 2
if ($LASTEXITCODE) { throw 'OpenMVS Android build failed' }
$package = Join-Path $repo 'android/app/src/main/jniLibs/arm64-v8a'
New-Item -ItemType Directory -Force -Path $package | Out-Null
Copy-Item -LiteralPath (Join-Path $out 'libstructura_openmvs.so') -Destination $package
$notices = Join-Path $repo 'android/app/src/main/assets/openmvs'
New-Item -ItemType Directory -Force -Path $notices | Out-Null
Copy-Item -LiteralPath (Join-Path $work 'src/openmvs/LICENSE') -Destination (Join-Path $notices 'LICENSE.txt')
Copy-Item -LiteralPath (Join-Path $work 'src/openmvs/COPYRIGHT.md') -Destination $notices
Write-Output "OpenMVS Android library: $package/libstructura_openmvs.so"
