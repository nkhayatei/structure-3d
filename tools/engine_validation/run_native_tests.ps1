param(
    [string]$Clang = '',
    [string]$OpenCvBuild = '',
    [string]$Python = ''
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
if (!$Clang) { $Clang = Join-Path $repo 'build/openmvs-deps/downloads/tools/clang/clang-21.1.8/bin/clang++.exe' }
if (!$OpenCvBuild) { $OpenCvBuild = Join-Path $repo 'build/engine-revision/deps/opencv/build' }
if (!$Python) { throw 'Pass -Python with a Python interpreter containing NumPy and Pillow.' }
foreach ($required in @($Clang, $Python, "$OpenCvBuild/include/opencv2/opencv.hpp", "$OpenCvBuild/x64/vc16/lib/opencv_world4120.lib")) {
    if (!(Test-Path -LiteralPath $required)) { throw "Missing dependency: $required" }
}
$out = Join-Path $repo 'build/engine-revision'
New-Item -ItemType Directory -Force -Path $out | Out-Null
$previousPath = $env:PATH
Push-Location $repo
try {
    $env:PATH = "$OpenCvBuild/x64/vc16/bin;$env:PATH"
    & $Clang -std=c++17 -O3 -UNDEBUG -Iandroid/app/src/main/cpp tools/openmvs/photo_sgm_test.cpp -o "$out/sgm-direct.exe"
    if ($LASTEXITCODE) { throw 'SGM test compilation failed' }
    & "$out/sgm-direct.exe"
    if ($LASTEXITCODE) { throw 'SGM equivalence failed' }
    & $Clang -std=c++17 -O3 -UNDEBUG "-I$OpenCvBuild/include" test/native_photo_geometry_test.cpp android/app/src/main/cpp/cap_markers.cpp android/app/src/main/cpp/surface_mesher.cpp "$OpenCvBuild/x64/vc16/lib/opencv_world4120.lib" -o "$out/photo-geometry-test.exe"
    if ($LASTEXITCODE) { throw 'Photo geometry test compilation failed' }
    & "$out/photo-geometry-test.exe"
    if ($LASTEXITCODE) { throw 'Photo geometry tests failed' }
    & $Clang -std=c++17 -O3 -UNDEBUG test/native_mesher_test.cpp -o "$out/native-mesher-test.exe"
    if ($LASTEXITCODE) { throw 'Environment mesher test compilation failed' }
    & "$out/native-mesher-test.exe" "$out/native-box.stm1"
    if ($LASTEXITCODE) { throw 'Environment mesher tests failed' }
    & $Python tools/engine_validation/generate_box_fixture.py
    if ($LASTEXITCODE) { throw 'Photo fixture generation failed' }
    & $Clang -std=c++17 -O3 -DNDEBUG "-I$OpenCvBuild/include" test/photo_reconstruction_replay.cpp android/app/src/main/cpp/photo_reconstruction.cpp android/app/src/main/cpp/cap_markers.cpp android/app/src/main/cpp/surface_mesher.cpp "$OpenCvBuild/x64/vc16/lib/opencv_world4120.lib" -o "$out/photo-replay.exe"
    if ($LASTEXITCODE) { throw 'Production photo replay compilation failed' }
    $replay = Join-Path $out ('box-replay-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
    New-Item -ItemType Directory -Path $replay | Out-Null
    & "$out/photo-replay.exe" "$out/synthetic-box/photo_input.sph1" $replay .18
    if ($LASTEXITCODE) { throw 'Production photo reconstruction failed' }
    Write-Output "Native tests passed. New replay: $replay"
    Write-Output 'Host fixtures do not establish phone performance or physical accuracy.'
} finally {
    Pop-Location
    $env:PATH = $previousPath
}
