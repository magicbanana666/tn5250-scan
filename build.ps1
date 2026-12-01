# Builds 5250Scan.apk without Gradle (aapt2 + javac + d8 + apksigner).
#
# Needs: JDK 17+ and an Android SDK with "build-tools;34.0.0" and "platforms;android-34", plus Python 3 as "py".
#   -Sdk  defaults to $env:ANDROID_HOME, then $env:ANDROID_SDK_ROOT
#   -Jdk  defaults to $env:JAVA_HOME (java/javac/keytool on PATH also work)
# ZXing core is downloaded from Maven Central into libs\ on the first build.
# A local signing key (tn5250.keystore, git-ignored) is created on the first build.
param(
  [string]$Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }),
  [string]$Jdk = $env:JAVA_HOME
)
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
if (-not $Sdk -or -not (Test-Path $Sdk)) { throw 'Android SDK not found: pass -Sdk or set ANDROID_HOME' }
if ($Jdk) { $env:JAVA_HOME = $Jdk; $env:Path = "$Jdk\bin;$env:Path" }
$zxing = Join-Path $here 'libs\zxing-core-3.5.3.jar'
if (-not (Test-Path $zxing)) {
  New-Item -ItemType Directory -Force (Split-Path $zxing) | Out-Null
  Invoke-WebRequest 'https://repo1.maven.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar' -OutFile $zxing
}
$bt  = Join-Path $Sdk 'build-tools\34.0.0'
$jar = Join-Path $Sdk 'platforms\android-34\android.jar'
$libs = Get-ChildItem "$here\libs" -Filter *.jar | ForEach-Object FullName
$out = Join-Path $here 'build'
Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$out\classes", "$out\dex" | Out-Null

& "$bt\aapt2.exe" compile --dir "$here\res" -o "$out\res.zip"
if ($LASTEXITCODE) { throw 'aapt2 compile failed' }
& "$bt\aapt2.exe" link -o "$out\base.apk" -I $jar --manifest "$here\AndroidManifest.xml" "$out\res.zip" --auto-add-overlay
if ($LASTEXITCODE) { throw 'aapt2 link failed' }

$src = Get-ChildItem "$here\src" -Recurse -Filter *.java | ForEach-Object FullName
$cp = (@($jar) + $libs) -join ';'
& javac -source 11 -target 11 -encoding UTF-8 -Xlint:-options -classpath $cp -d "$out\classes" $src
if ($LASTEXITCODE) { throw 'javac failed' }
$classes = Get-ChildItem "$out\classes" -Recurse -Filter *.class | ForEach-Object FullName
& "$bt\d8.bat" --release --min-api 26 --lib $jar --output "$out\dex" $classes $libs
if ($LASTEXITCODE) { throw 'd8 failed' }

py -I -c "import zipfile,sys; z=zipfile.ZipFile(sys.argv[1],'a',zipfile.ZIP_DEFLATED); z.write(sys.argv[2],'classes.dex'); z.close()" "$out\base.apk" "$out\dex\classes.dex"
if ($LASTEXITCODE) { throw 'adding classes.dex failed (needs Python 3 as "py")' }

& "$bt\zipalign.exe" -f -p 4 "$out\base.apk" "$out\aligned.apk"
$ks = Join-Path $here 'tn5250.keystore'
if (-not (Test-Path $ks)) {
  & keytool -genkeypair -keystore $ks -storepass tn5250scan -keypass tn5250scan -alias tn5250 -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=5250 Scan" 2>&1 | Out-Null
}
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:tn5250scan --key-pass pass:tn5250scan --out "$here\5250Scan.apk" "$out\aligned.apk"
if ($LASTEXITCODE) { throw 'apksigner failed' }
Get-Item "$here\5250Scan.apk" | Select-Object Name, Length
