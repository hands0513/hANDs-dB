#requires -version 7
# Windows port of native/build.sh (aapt2 -> kotlinc -> d8 -> package -> zipalign -> apksigner)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$T      = "D:\android-toolchain"
$JDK    = "$T\jdk17\jdk-17.0.21.1+2"
$BT     = "$T\sdk\build-tools\34.0.0"
$AJ     = "$T\sdk\platforms\android-34\android.jar"
$KOTLJC = "$T\dl\kotlin-compiler-fat.jar"
$KSTD   = "$T\dl\kotlin-stdlib.jar"
$KCP    = "$KOTLJC;$KSTD;$T\dl\kotlinx-coroutines-core-jvm.jar;$T\dl\kotlin-daemon-embeddable.jar;$T\dl\kotlin-reflect.jar;$T\dl\trove4j.jar;$T\dl\annotations-13.0.jar"
$PROJ   = "D:\hANDs-dB\native"
$APP    = "$PROJ\app\src\main"
$B      = "$PROJ\build"
$OUTDIR = "D:\hANDs-dB\dist"
$OUT    = "$OUTDIR\hANDs-dB-v0.1.5.26-mdl.apk"

$env:JAVA_HOME = $JDK
$env:PATH = "$JDK\bin;$env:PATH"

function Step($name) { Write-Output ""; Write-Output "==== $name ====" }

if (Test-Path -LiteralPath $B) {
  for ($i = 1; $i -le 6; $i++) {
    try { [System.IO.Directory]::Delete($B, $true); break }
    catch { Write-Output "  clean retry $i : $($_.Exception.Message)"; Start-Sleep -Milliseconds 800 }
  }
  if (Test-Path -LiteralPath $B) {
    # 还有残留（杀软/索引器短暂占用）：改名让路，用全新的 build
    $stale = "$B.stale-" + (Get-Date -Format "HHmmss")
    Move-Item -LiteralPath $B -Destination $stale
    Write-Output "  build dir locked -> moved to $stale"
    Remove-Item -LiteralPath $stale -Recurse -Force -ErrorAction SilentlyContinue
  }
}
New-Item -ItemType Directory -Force -Path "$B\gen","$B\classes","$B\dex",$OUTDIR | Out-Null

if (-not (Test-Path -LiteralPath "$PROJ\libs\ort-classes.jar")) { throw "missing libs\ort-classes.jar" }

Step "1/6 aapt2 compile"
& "$BT\aapt2.exe" compile --dir "$APP\res" -o "$B\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Step "2/6 aapt2 link"
& "$BT\aapt2.exe" link -o "$B\unsigned.apk" -I $AJ --manifest "$APP\AndroidManifest.xml" --java "$B\gen" -A "$APP\assets" "$B\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Step "3/6 kotlinc"
$srcs = Get-ChildItem -LiteralPath "$APP\java\com\hands\db" -Filter *.kt | ForEach-Object { $_.FullName }
Write-Output ("sources: {0} files, {1:N0} KB" -f $srcs.Count, (($srcs | Get-Item | Measure-Object Length -Sum).Sum / 1KB))
$kArgs = @(
  "-cp", $KCP,
  "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
  "-classpath", "$AJ;$PROJ\libs\ort-classes.jar;$KSTD",
  "-no-stdlib", "-no-reflect",
  "-jvm-target", "17",
  "-d", "$B\classes"
) + $srcs
& "$JDK\bin\java.exe" @kArgs
if ($LASTEXITCODE -ne 0) { throw "kotlinc failed" }
$cls = Get-ChildItem -LiteralPath "$B\classes" -Filter *.class -Recurse
Write-Output ("classes: {0}" -f $cls.Count)

Step "4/6 d8"
& "$JDK\bin\jar.exe" --create --file "$B\classes.jar" -C "$B\classes" .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }
& "$BT\d8.bat" --lib $AJ --release --min-api 26 --output "$B\dex" "$B\classes.jar" "$KSTD" "$PROJ\libs\ort-classes.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }
Get-ChildItem -LiteralPath "$B\dex" | Select-Object Name, @{ n = 'MB'; e = { [math]::Round($_.Length / 1MB, 2) } } | Format-Table -AutoSize

Step "5/6 package (add classes.dex + lib/arm64-v8a as STORED)"
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$tmp = "$B\packed.apk"
$soFiles = Get-ChildItem -LiteralPath "$PROJ\libs\jni\arm64-v8a" -Filter *.so -File
$zipIn = [System.IO.Compression.ZipFile]::OpenRead("$B\unsigned.apk")
$fs = [System.IO.File]::Create($tmp)
$zipOut = [System.IO.Compression.ZipArchive]::new($fs, [System.IO.Compression.ZipArchiveMode]::Create)
try {
  foreach ($e in $zipIn.Entries) {
    # aapt2 on Windows writes asset paths with backslashes; Android only looks up '/' 
    $entryName = $e.FullName.Replace('\', '/')
    # 保持原有压缩方式：resources.arsc 在 targetSdk 30+ 必须 STORED，重压会装不上
    $lvl = if ($e.CompressedLength -eq $e.Length) {
      [System.IO.Compression.CompressionLevel]::NoCompression
    } else { [System.IO.Compression.CompressionLevel]::Optimal }
    $ne = $zipOut.CreateEntry($entryName, $lvl)
    $ne.LastWriteTime = $e.LastWriteTime
    $inS = $e.Open(); $outS = $ne.Open()
    $inS.CopyTo($outS); $outS.Dispose(); $inS.Dispose()
  }
  $dex = [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zipOut, "$B\dex\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal)
  foreach ($so in $soFiles) {
    $ne = $zipOut.CreateEntry("lib/arm64-v8a/$($so.Name)", [System.IO.Compression.CompressionLevel]::NoCompression)
    $outS = $ne.Open(); $inS = [System.IO.File]::OpenRead($so.FullName)
    $inS.CopyTo($outS); $outS.Dispose(); $inS.Dispose()
    Write-Output ("  lib/arm64-v8a/{0}  {1:N1} MB (stored)" -f $so.Name, ($so.Length / 1MB))
  }
} finally {
  $zipOut.Dispose(); $fs.Dispose(); $zipIn.Dispose()
}
Move-Item -LiteralPath $tmp -Destination "$B\unsigned.apk" -Force

& "$BT\zipalign.exe" -f -p 4 "$B\unsigned.apk" "$B\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

# 硬校验：resources.arsc 必须是 STORED，否则 Android 11+ 拒绝安装
$chk = & "$BT\zipalign.exe" -c -v 4 "$B\aligned.apk" 2>&1 | Select-String -Pattern "resources\.arsc"
Write-Output "  $chk"
if ($chk -match "compressed") { throw "resources.arsc is compressed -> INSTALL_PARSE_FAILED_RESOURCES_ARSC_COMPRESSED" }

Step "6/6 sign"
$ks = "$PROJ\handsdb-v001.keystore"
if (-not (Test-Path -LiteralPath $ks)) {
  & "$JDK\bin\keytool.exe" -genkeypair -keystore $ks -alias handsdb -keyalg RSA -keysize 2048 `
    -validity 10000 -storepass handsdb123 -keypass handsdb123 -dname "CN=hANDs dB" -noprompt
  if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
  Write-Output "  generated new keystore: $ks"
} else { Write-Output "  reuse keystore: $ks" }

& "$BT\apksigner.bat" sign --ks $ks --ks-pass pass:handsdb123 --key-pass pass:handsdb123 `
  --min-sdk-version 26 --out $OUT "$B\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

& "$BT\apksigner.bat" verify --print-certs $OUT
& "$BT\aapt2.exe" dump badging $OUT | Select-Object -First 6

Step "RESULT"
Get-Item -LiteralPath $OUT | Select-Object FullName, @{ n = 'MB'; e = { [math]::Round($_.Length / 1MB, 1) } } | Format-List
