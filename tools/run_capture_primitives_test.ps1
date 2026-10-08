param(
    [string]$JavaExe = 'C:/Program Files/Android/Android Studio/jbr/bin/java.exe',
    [string]$GradleCache = 'C:/Users/engkh/.gradle/caches/modules-2/files-2.1'
)
$ErrorActionPreference = 'Stop'
function FindJar([string]$artifact, [string]$version) {
    $path = Join-Path $GradleCache "$artifact/$version"
    $jar = Get-ChildItem -LiteralPath $path -Recurse -Filter '*.jar' | Select-Object -First 1
    if (!$jar) { throw "Missing cached dependency: $artifact $version" }
    return $jar.FullName
}
$stdlib = FindJar 'org.jetbrains.kotlin/kotlin-stdlib' '2.2.21'
$compilerJars = @(
    (FindJar 'org.jetbrains.kotlin/kotlin-compiler-embeddable' '2.2.21'),
    $stdlib,
    (FindJar 'org.jetbrains.kotlin/kotlin-reflect' '2.2.21'),
    (FindJar 'org.jetbrains.kotlin/kotlin-script-runtime' '2.2.21'),
    (FindJar 'org.jetbrains.intellij.deps/trove4j' '1.0.20200330'),
    (FindJar 'org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm' '1.10.2'),
    (FindJar 'org.jetbrains/annotations' '13.0')
)
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$outputDir = Join-Path $repoRoot 'build/capture-tests'
New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
$jarPath = Join-Path $outputDir 'capture-tests.jar'
$sources = @(
    (Join-Path $repoRoot 'android/app/src/main/kotlin/com/scan3d/structura/ScanPointStore.kt'),
    (Join-Path $repoRoot 'android/app/src/main/kotlin/com/scan3d/structura/YuvSnapshot.kt'),
    (Join-Path $repoRoot 'android/app/src/main/kotlin/com/scan3d/structura/PhotoFrameQuality.kt'),
    (Join-Path $repoRoot 'android/app/src/main/kotlin/com/scan3d/structura/PhotoOrientation.kt'),
    (Join-Path $repoRoot 'android/app/src/main/kotlin/com/scan3d/structura/PhotoKeyframeSelector.kt'),
    (Join-Path $repoRoot 'android/app/src/main/kotlin/com/scan3d/structura/ObjectCaptureBounds.kt'),
    (Join-Path $repoRoot 'android/app/src/main/kotlin/com/scan3d/structura/ObjectTrackingPreview.kt'),
    (Join-Path $repoRoot 'android/app/src/main/kotlin/com/scan3d/structura/CaptureDistanceGuide.kt'),
    (Join-Path $repoRoot 'android/app/src/main/kotlin/com/scan3d/structura/PhotoSurfaceGeometry.kt'),
    (Join-Path $repoRoot 'test/capture_primitives_test.kt')
)
& $JavaExe -cp ($compilerJars -join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath $stdlib -d $jarPath @sources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $JavaExe -cp "$jarPath;$stdlib" com.scan3d.structura.Capture_primitives_testKt
exit $LASTEXITCODE
