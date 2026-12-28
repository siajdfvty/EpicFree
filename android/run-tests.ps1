# 运行纯 Java 逻辑回归测试（不需要 Gradle / 模拟器）
# 用法：pwsh -File run-tests.ps1 [-Sdk <Android SDK 目录>] [-Jdk <JDK 17 目录>]
# SDK / JDK 默认读取环境变量 ANDROID_HOME（或 ANDROID_SDK_ROOT）/ JAVA_HOME，也可用参数显式指定。
param(
    [string]$Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "" }),
    [string]$Jdk = $env:JAVA_HOME
)
$ErrorActionPreference = "Stop"
if (-not $Sdk) { throw "未指定 Android SDK 目录：请设置环境变量 ANDROID_HOME，或用 -Sdk 传入" }
if (-not $Jdk) { throw "未指定 JDK 17 目录：请设置环境变量 JAVA_HOME，或用 -Jdk 传入" }
$root = $PSScriptRoot
$androidJar = Join-Path $Sdk "platforms\android-34\android.jar"
$jsonJar = Join-Path $root "tests\lib\json-20240303.jar"
$javac = Join-Path $Jdk "bin\javac.exe"
$java = Join-Path $Jdk "bin\java.exe"
if (-not (Test-Path $androidJar)) { throw "找不到 android.jar：$androidJar" }
if (-not (Test-Path $jsonJar)) { throw "找不到测试用 org.json：$jsonJar" }
$cp = "$jsonJar;$androidJar"

$work = Join-Path $env:TEMP ("epicfree_tests_" + $PID)
New-Item -ItemType Directory -Force -Path $work | Out-Null
try {
    $src = @(
        (Join-Path $root "java\com\epicfree\app\Game.java"),
        (Join-Path $root "java\com\epicfree\app\History.java"),
        (Join-Path $root "java\com\epicfree\app\EpicApi.java"),
        (Join-Path $root "java\com\epicfree\app\Protocol.java"),
        (Join-Path $root "java\com\epicfree\app\ClaimTexts.java"),
        (Join-Path $root "java\com\epicfree\app\Prefs.java"),
        (Join-Path $root "java\com\epicfree\app\AccountStore.java"),
        (Join-Path $root "java\com\epicfree\app\ClaimPrefs.java"),
        (Join-Path $root "java\com\epicfree\app\Util.java"),
        (Join-Path $root "tests\FakePrefs.java"),
        (Join-Path $root "tests\LogicTests.java")
    )
    & $javac -encoding UTF-8 --release 17 -classpath $cp -d $work @src
    if ($LASTEXITCODE -ne 0) { throw "测试编译失败" }
    & $java -cp "$work;$cp" com.epicfree.app.LogicTests
    if ($LASTEXITCODE -ne 0) { throw "测试未通过" }
} finally {
    if (Test-Path $work) { Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue }
}