$ErrorActionPreference = 'Stop'
$runtime = (Resolve-Path -LiteralPath "$PSScriptRoot\..\..\office-runtime\relay").Path
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$app = Join-Path $runtime 'app'
$mainJar = Get-ChildItem -LiteralPath $app -Filter 'composeApp-desktop-*.jar' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (!$mainJar) { throw '随心控桌面程序包不存在' }
$classpath = @($mainJar.FullName) + @(Get-ChildItem -LiteralPath $app -Filter '*.jar' | Where-Object Name -notlike 'composeApp-desktop-*.jar' | ForEach-Object FullName) -join ';'
$log = Join-Path $env:LOCALAPPDATA 'FreeControl\logs\office-relay-console.log'
$stdout = Join-Path $env:LOCALAPPDATA 'FreeControl\logs\office-relay-out.log'
$options = @(
    '-Dphoneinput.lan=192.168.1.240'
    '-Dphoneinput.office=100.81.177.63'
    '-Dcompose.application.resources.dir=app\resources'
    '-Dcompose.application.configure.swing.globals=true'
    "-Dskiko.library.path=`"$runtime\app`""
    '-cp', $classpath, 'app.phoneinput.desktop.net.OfficeRelay'
)
while ($true) {
    $process = Start-Process -FilePath $java -ArgumentList $options -WorkingDirectory $runtime -WindowStyle Hidden -RedirectStandardError $log -RedirectStandardOutput $stdout -PassThru
    $process.WaitForExit()
    if ([Environment]::HasShutdownStarted) { break }
    Start-Sleep -Seconds 5
}
