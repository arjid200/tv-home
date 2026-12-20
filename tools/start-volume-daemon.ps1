param(
    [string]$TvIp = "10.238.17.16:5555",
    [string]$EventDevice = "/dev/input/event4"
)

$ErrorActionPreference = "Stop"
$SDK = "C:\Users\Arjid\android-sdk"
$BT = "$SDK\build-tools\34.0.0"
$JAR = "$SDK\platforms\android-34\android.jar"
$toolsDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$tmpBuild = Join-Path $env:TEMP "vol_daemon_build"

if (Test-Path $tmpBuild) { Remove-Item $tmpBuild -Recurse -Force }
New-Item -ItemType Directory -Path "$tmpBuild\classes" -Force | Out-Null

& javac -encoding UTF-8 --release 11 -classpath $JAR -d "$tmpBuild\classes" (Join-Path $toolsDir "VolumeHoldDaemon.java")
$classes = Get-ChildItem "$tmpBuild\classes" -Filter "*.class" | Select-Object -ExpandProperty FullName
$classesArg = ($classes | ForEach-Object { "`"$_`"" }) -join ' '
cmd.exe /c "`"$BT\d8.bat`" --min-api 30 --lib `"$JAR`" --output `"$tmpBuild\vol_daemon.jar`" $classesArg"

$env:PATH = "C:\Users\Arjid\platform-tools;$env:PATH"
adb connect $TvIp | Out-Null
adb shell "pkill -x vol_daemon 2>/dev/null"
adb push "$tmpBuild\vol_daemon.jar" /data/local/tmp/vol_daemon.jar
adb shell "setsid sh -c 'CLASSPATH=/data/local/tmp/vol_daemon.jar app_process /system/bin --nice-name=vol_daemon VolumeHoldDaemon $EventDevice >/data/local/tmp/vol_daemon.log 2>&1' </dev/null >/dev/null 2>&1 &"
Start-Sleep -Seconds 1
adb shell "cat /data/local/tmp/vol_daemon.log"
