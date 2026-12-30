# Direct aapt2 + javac + R8 + 7z + zipalign + apksigner build (no Gradle!)
# Usage: .\build-tiny.ps1 [-Install]
param(
    [switch]$Install
)
$ErrorActionPreference = 'Stop'

$Root       = $PSScriptRoot
$Sdk        = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:LOCALAPPDATA\Android\Sdk" }
$BuildTools = "$Sdk\build-tools\35.0.0"
$AndroidJar = "$Sdk\platforms\android-35\android.jar"
$Aapt2      = "$BuildTools\aapt2.exe"
$ZipAlign   = "$BuildTools\zipalign.exe"
$D8Jar      = "$BuildTools\lib\d8.jar"
$ApkSigner  = "$BuildTools\lib\apksigner.jar"
$SevenZip   = "C:\Program Files\7-Zip\7z.exe"
$Keystore   = "$Root\tinyhome-ec.keystore"
$KeyAlias   = "k"

$VersionCode = 33
$VersionName = "0.5.11"
$MinSdk      = 26
$TargetSdk   = 35
$Pkg         = "com.cutbypham.tinyhome"

$OutDir = "$Root\build-tiny"
$EctExe = (Get-ChildItem -Recurse "$OutDir\ect" -Filter 'ect.exe' -ErrorAction SilentlyContinue | Select-Object -First 1).FullName
if (Test-Path $OutDir) {
    Get-ChildItem $OutDir | Where-Object { $_.Name -ne 'ect' -and $_.Name -ne 'ect.zip' } | Remove-Item -Recurse -Force
}
New-Item -ItemType Directory -Force -Path "$OutDir\res-flat", "$OutDir\gen", "$OutDir\classes", "$OutDir\dex", "$OutDir\stage" | Out-Null

$sw = [Diagnostics.Stopwatch]::StartNew()

Write-Host "[1/6] aapt2 link (zero resources)..." -ForegroundColor Cyan
# Generate a trimmed manifest for aapt2 (inject package attribute + strip comments)
$rawManifest = Get-Content "$Root\app\src\main\AndroidManifest.xml" -Raw
$rawManifest = $rawManifest -replace '<!--[\s\S]*?-->', ''
$rawManifest = $rawManifest -replace '<manifest xmlns:android="http://schemas.android.com/apk/res/android">', "<manifest xmlns:android=`"http://schemas.android.com/apk/res/android`" package=`"$Pkg`">"
Set-Content -Path "$OutDir\AndroidManifest.xml" -Value $rawManifest -Encoding UTF8

& $Aapt2 link `
    -I $AndroidJar `
    --manifest "$OutDir\AndroidManifest.xml" `
    --min-sdk-version $MinSdk `
    --target-sdk-version $TargetSdk `
    --version-code $VersionCode `
    --version-name $VersionName `
    --no-version-vectors `
    --no-compile-sdk-metadata `
    --no-xml-namespaces `
    -o "$OutDir\unsigned-opt.apk"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/6] javac..." -ForegroundColor Cyan
$javaFiles = @(
    Get-ChildItem -Recurse "$Root\app\src\main\java" -Filter '*.java' | ForEach-Object { $_.FullName }
    Get-ChildItem -Recurse "$OutDir\gen" -Filter '*.java' | ForEach-Object { $_.FullName }
)
& javac -encoding UTF-8 -source 17 -target 17 -cp $AndroidJar -Xlint:-options -d "$OutDir\classes" $javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/6] R8 shrink + optimize..." -ForegroundColor Cyan
$gradleDex = "$Root\app\build\intermediates\dex\release\minifyReleaseWithR8\classes.dex"
if (Test-Path $gradleDex) {
    Write-Host "Using Gradle's newer R8 classes.dex" -ForegroundColor DarkGray
    Copy-Item $gradleDex "$OutDir\dex\classes.dex" -Force
} else {
    $classFiles = Get-ChildItem -Recurse "$OutDir\classes" -Filter '*.class' | ForEach-Object { $_.FullName }
    $extraRules = @"
-include $OutDir\aapt_rules.pro
-repackageclasses ""
-allowaccessmodification
-overloadaggressively
-dontusemixedcaseclassnames
-keep public class $Pkg.MainActivity { public <init>(); }
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
    public static int i(...);
    public static int w(...);
}
"@
    Set-Content -Path "$OutDir\r8.pro" -Value $extraRules -Encoding ASCII

    & java -cp $D8Jar com.android.tools.r8.R8 `
        --release `
        --min-api $MinSdk `
        --lib $AndroidJar `
        --output "$OutDir\dex" `
        --pg-conf "$OutDir\r8.pro" `
        $classFiles
    if ($LASTEXITCODE -ne 0) { throw "R8 failed" }
}

Write-Host "[5/6] TinyAxmlOpt + Repack with 7z + ECT..." -ForegroundColor Cyan
# Extract optimized apk contents into stage/
& $SevenZip x -y "$OutDir\unsigned-opt.apk" "-o$OutDir\stage" | Out-Null
& javac -encoding UTF-8 -d "$OutDir" "$Root\TinyAxmlOpt.java"
if ($LASTEXITCODE -ne 0) { throw "javac TinyAxmlOpt failed" }
& java -cp "$OutDir" TinyAxmlOpt "$OutDir\stage\AndroidManifest.xml" "$OutDir\stage\AndroidManifest.xml"
if ($LASTEXITCODE -ne 0) { throw "TinyAxmlOpt failed" }
Copy-Item "$OutDir\dex\classes.dex" "$OutDir\stage\classes.dex" -Force
# Remove resources.arsc & any leftover META-INF (zero-resource APK!)
if (Test-Path "$OutDir\stage\META-INF") { Remove-Item -Recurse -Force "$OutDir\stage\META-INF" }
if (Test-Path "$OutDir\stage\resources.arsc") { Remove-Item -Force "$OutDir\stage\resources.arsc" }

Push-Location "$OutDir\stage"
$apk7z = "$OutDir\repacked.apk"
$toCompress = Get-ChildItem -Recurse -File | ForEach-Object {
    $_.FullName.Substring((Get-Location).Path.Length + 1)
}
& $SevenZip a -tzip -mm=Deflate -mx=9 -mfb=258 -mpass=15 -mtc=off $apk7z $toCompress | Out-Null
if ($LASTEXITCODE -ne 0) { Pop-Location; throw "7z compress failed" }
Pop-Location
if ($EctExe -and (Test-Path $EctExe)) {
    Write-Host "Running ECT -9 -zip optimization..." -ForegroundColor DarkGray
    & $EctExe -9 -zip $apk7z | Out-Null
}

Write-Host "[6/6] zipalign + TinyV2Sign (zero-padding v2) + verify..." -ForegroundColor Cyan
& $ZipAlign -f 4 "$OutDir\repacked.apk" "$OutDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

& javac -encoding UTF-8 -d "$OutDir" "$Root\TinyV2Sign.java"
if ($LASTEXITCODE -ne 0) { throw "javac TinyV2Sign failed" }

$FinalApk = "$OutDir\tiny-home-v$VersionName-tiny.apk"
& java -cp "$OutDir" TinyV2Sign "$OutDir\aligned.apk" $FinalApk $Keystore android $KeyAlias android
if ($LASTEXITCODE -ne 0) { throw "TinyV2Sign failed" }

& java -jar $ApkSigner verify $FinalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

$sw.Stop()
$item = Get-Item $FinalApk
Write-Host ""
Write-Host ("DONE in {0:N1}s -> {1}" -f $sw.Elapsed.TotalSeconds, $FinalApk) -ForegroundColor Green
Write-Host ("APK_BYTES={0}  APK_KB={1}" -f $item.Length, [math]::Round($item.Length / 1024, 2)) -ForegroundColor Green

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($FinalApk)
$sum = 0
$zip.Entries | Sort-Object CompressedLength -Descending | ForEach-Object {
    $sum += $_.CompressedLength
    "{0,8} / {1,8}  {2}" -f $_.CompressedLength, $_.Length, $_.FullName
}
"ZIP_ENTRIES_COMPRESSED_SUM=$sum  OVERHEAD_AND_SIG=$($item.Length - $sum)"
$zip.Dispose()

if ($Install) {
    Write-Host ""
    Write-Host "Installing to device..." -ForegroundColor Cyan
    adb install -r $FinalApk
    adb shell dumpsys package $Pkg | Select-String 'versionCode=|versionName='
    adb logcat -c
    adb shell am force-stop $Pkg
    adb shell am start -W -n "$Pkg/.MainActivity"
    Start-Sleep -Milliseconds 1200
    $err = adb logcat -d -s AndroidRuntime:E
    if ($err -match 'AndroidRuntime') { $err } else { 'LOGCAT=CLEAN' }
}
