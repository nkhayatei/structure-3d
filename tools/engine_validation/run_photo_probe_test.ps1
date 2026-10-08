param([string]$JavaHome='C:/Program Files/Android/Android Studio/jbr')
$ErrorActionPreference='Stop'
$repo=(Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$cache='C:/Users/engkh/.gradle/caches/modules-2/files-2.1'
function Jar([string]$artifact,[string]$version) {
    $found=Get-ChildItem -LiteralPath "$cache/$artifact/$version" -Recurse -Filter '*.jar' | Select-Object -First 1
    if(!$found){throw "Missing $artifact $version"};return $found.FullName
}
$stdlib=Jar 'org.jetbrains.kotlin/kotlin-stdlib' '2.2.21'
$compiler=@((Jar 'org.jetbrains.kotlin/kotlin-compiler-embeddable' '2.2.21'),$stdlib,
    (Jar 'org.jetbrains.kotlin/kotlin-reflect' '2.2.21'),(Jar 'org.jetbrains.kotlin/kotlin-script-runtime' '2.2.21'),
    (Jar 'org.jetbrains.intellij.deps/trove4j' '1.0.20200330'),(Jar 'org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm' '1.10.2'),(Jar 'org.jetbrains/annotations' '13.0'))
$output=Join-Path $repo 'build/engine-revision/photo-probe-host'
New-Item -ItemType Directory -Force -Path $output | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
$aar=Get-ChildItem -LiteralPath "$cache/com.google.ar/core/1.48.0" -Recurse -Filter '*.aar' | Select-Object -First 1
$archive=[IO.Compression.ZipFile]::OpenRead($aar.FullName)
try { [IO.Compression.ZipFileExtensions]::ExtractToFile($archive.GetEntry('classes.jar'),"$output/arcore.jar",$true) } finally { $archive.Dispose() }
@'
package android.util;
public class Log {
  public static int d(String tag, String message) { return 0; }
  public static int w(String tag, String message, Throwable error) { error.printStackTrace(); return 0; }
}
'@ | Set-Content -Encoding ascii "$output/Log.java"
& "$JavaHome/bin/javac.exe" -d "$output/classes" "$output/Log.java"
if($LASTEXITCODE){throw 'Host logging shim failed'}
$opencv=Join-Path $repo 'build/engine-revision/deps/opencv/build'
Copy-Item -LiteralPath "$opencv/java/x64/opencv_java4120.dll" -Destination "$output/opencv_java4.dll"
$android='C:/Users/engkh/AppData/Local/Android/sdk/platforms/android-36/android.jar'
$classpath=@($stdlib,"$output/arcore.jar","$opencv/java/opencv-4120.jar",$android) -join ';'
$sources=@('PhotoSurfaceProbe.kt','PhotoSurfaceGeometry.kt','DepthSurfaceProbe.kt','CaptureDistanceGuide.kt') | ForEach-Object { Join-Path $repo "android/app/src/main/kotlin/com/scan3d/structura/$_" }
$sources+=Join-Path $repo 'test/photo_surface_probe_host_test.kt'
& "$JavaHome/bin/java.exe" -cp ($compiler -join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath $classpath -d "$output/test.jar" @sources
if($LASTEXITCODE){throw 'Production tracker test compilation failed'}
$oldPath=$env:PATH
try {
    $env:PATH="$opencv/x64/vc16/bin;$env:PATH"
    & "$JavaHome/bin/java.exe" "-Djava.library.path=$output" -cp "$output/classes;$output/test.jar;$classpath" com.scan3d.structura.Photo_surface_probe_host_testKt
    if($LASTEXITCODE){throw 'Production tracker regression failed'}
} finally { $env:PATH=$oldPath }
