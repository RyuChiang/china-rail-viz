$ErrorActionPreference = "Stop"

$jdk21 = "D:\Develop\Java\JDK-21"
if (-not (Test-Path "$jdk21\bin\java.exe")) {
    Write-Error "未找到 JDK 21：$jdk21"
    exit 1
}

$env:JAVA_HOME = $jdk21
$env:Path = "$jdk21\bin;$env:Path"

$repoRoot = Split-Path -Parent $PSScriptRoot
$backendDir = Join-Path $repoRoot "backend"

Write-Host "使用 JAVA_HOME=$env:JAVA_HOME 启动后端服务..." -ForegroundColor Cyan
Set-Location $backendDir
mvn spring-boot:run "-Dspring-boot.run.jvmArguments=-Djava.net.preferIPv4Stack=true"
