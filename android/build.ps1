# Epic喜加一 — 不依赖 Gradle 的最小构建脚本（aapt2 + javac + d8 + zipalign + apksigner）
# 用法：pwsh -File build.ps1 [-Sdk <Android SDK 目录>] [-Jdk <JDK 17 目录>] [-OutDir <输出目录>]
# 说明：aapt2 不认含中文的路径，先把工程复制到纯英文临时目录再编译，成品复制到 -OutDir。
# SDK / JDK 默认读取环境变量 ANDROID_HOME（或 ANDROID_SDK_ROOT）/ JAVA_HOME，也可用参数显式指定。
param(
    [string]$Sdk       = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "" }),
    [string]$Jdk       = $env:JAVA_HOME,
    [string]$OutDir    = (Split-Path -Parent $PSScriptRoot),
    [string]$AppName   = "Epic喜加一",
    [int]$VersionCode  = 23,
    [string]$VersionName = "1.6.1"
)

$ErrorActionPreference = "Stop"
if (-not $Sdk) { throw "未指定 Android SDK 目录：请设置环境变量 ANDROID_HOME，或用 -Sdk 传入（需包含 platforms\android-34 与 build-tools\34.0.0）" }
if (-not $Jdk) { throw "未指定 JDK 17 目录：请设置环境变量 JAVA_HOME，或用 -Jdk 传入" }
if (-not (Test-Path $Sdk))  { throw "找不到 Android SDK：$Sdk（可用 -Sdk 或环境变量 ANDROID_HOME 指定）" }
if (-not (Test-Path $Jdk))  { throw "找不到 JDK：$Jdk（可用 -Jdk 或环境变量 JAVA_HOME 指定）" }
$src = $PSScriptRoot
$bt = Join-Path $Sdk "build-tools\34.0.0"
$androidJar = Join-Path $Sdk "platforms\android-34\android.jar"
$java = Join-Path $Jdk "bin\java.exe"
$javac = Join-Path $Jdk "bin\javac.exe"
$jarTool = Join-Path $Jdk "bin\jar.exe"
$keytool = Join-Path $Jdk "bin\keytool.exe"
$aapt2 = Join-Path $bt "aapt2.exe"
$zipalign = Join-Path $bt "zipalign.exe"
$d8Jar = Join-Path $bt "lib\d8.jar"
$apksignerJar = Join-Path $bt "lib\apksigner.jar"
# 仅用于本地自动生成的签名证书（未自备 android\keystore\epicfree.jks 时），请按需改成自己的
$ksPass = "epicfree-demo-pass"
$ksAlias = "epicfree"

$work = Join-Path $env:TEMP ("epicfree_android_build_" + $PID)
if (Test-Path $work) { Remove-Item $work -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$work\src", "$work\gen", "$work\classes", "$work\dex" | Out-Null
Copy-Item "$src\AndroidManifest.xml" "$work\src\" -Force
Copy-Item "$src\res" "$work\src\res" -Recurse -Force
Copy-Item "$src\java" "$work\src\java" -Recurse -Force
Copy-Item "$src\assets" "$work\src\assets" -Recurse -Force

Write-Host "[1/8] aapt2 compile"
& $aapt2 compile --dir "$work\src\res" -o "$work\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }

Write-Host "[2/8] aapt2 link"
& $aapt2 link -o "$work\base.apk" -I $androidJar --manifest "$work\src\AndroidManifest.xml" `
    --java "$work\gen" --min-sdk-version 26 --target-sdk-version 34 `
    --version-code $VersionCode --version-name $VersionName `
    -A "$work\src\assets" "$work\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

Write-Host "[3/8] javac"
$sources = @()
$sources += (Get-ChildItem "$work\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$sources += (Get-ChildItem "$work\src\java" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
& $javac -encoding UTF-8 --release 17 -nowarn -classpath "$androidJar" -d "$work\classes" @sources
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

Write-Host "[4/8] jar classes"
& $jarTool cf "$work\classes.jar" -C "$work\classes" .
if ($LASTEXITCODE -ne 0) { throw "jar 失败" }

Write-Host "[5/8] d8 -> classes.dex"
& $java -cp $d8Jar com.android.tools.r8.D8 --release --lib $androidJar --min-api 26 --output "$work\dex" "$work\classes.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

Write-Host "[6/8] 打包 dex + zipalign"
& $jarTool uf "$work\base.apk" -C "$work\dex" classes.dex
if ($LASTEXITCODE -ne 0) { throw "写入 classes.dex 失败" }
& $zipalign -f -p 4 "$work\base.apk" "$work\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

Write-Host "[7/8] 签名"
$keystore = "$work\keystore\epicfree.jks"
New-Item -ItemType Directory -Force -Path "$work\keystore" | Out-Null
if (Test-Path "$src\keystore\epicfree.jks") { Copy-Item "$src\keystore\epicfree.jks" $keystore -Force }
if (-not (Test-Path $keystore)) {
    & $keytool -genkeypair -keystore $keystore -alias $ksAlias -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass $ksPass -keypass $ksPass -dname "CN=EpicFree, OU=EpicFree, O=EpicFree, L=Dongguan, C=CN"
    if ($LASTEXITCODE -ne 0) { throw "生成签名证书失败" }
}
$finalApk = "$work\app-release.apk"
& $java -jar $apksignerJar sign --ks $keystore --ks-key-alias $ksAlias `
    --ks-pass "pass:$ksPass" --key-pass "pass:$ksPass" `
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
    --out $finalApk "$work\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner 失败" }
New-Item -ItemType Directory -Force -Path "$src\keystore" | Out-Null
Copy-Item $keystore "$src\keystore\epicfree.jks" -Force

Write-Host "[8/8] 校验"
& $java -jar $apksignerJar verify --verbose --print-certs $finalApk
& $aapt2 dump badging $finalApk | Select-Object -First 4

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$dest = Join-Path $OutDir "$AppName.apk"
Copy-Item $finalApk $dest -Force
Write-Host "OK -> $dest  ($([math]::Round((Get-Item $dest).Length/1KB,1)) KB)"
if ($work -and (Test-Path $work)) { Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue }