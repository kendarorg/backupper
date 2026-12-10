# Builds everything into release/{docker,net,android,java}. Usage: ./release.ps1 [-Skip docker,net,android,java]
param([string[]]$Skip = @())
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$rel = Join-Path $root 'release'
$gradlew = Join-Path $root 'gradlew.bat'

function Reset-Dir($p) { if (Test-Path $p) { Remove-Item $p -Recurse -Force }; New-Item -ItemType Directory $p | Out-Null }
function Write-Text { param($p, [Parameter(ValueFromPipeline=$true)]$t) process { [IO.File]::WriteAllText($p, ($t -replace '\r?\n', "`r`n"), (New-Object Text.UTF8Encoding $false)) } }
function Run($exe, $argList) { & $exe @argList; if ($LASTEXITCODE -ne 0) { throw "$exe failed ($LASTEXITCODE)" } }

# Gradle needs JDK 17+: if JAVA_HOME is missing or older, use the newest IntelliJ JDK (~/.jdks)
function Get-JdkMajor($h) {
    if (-not $h -or -not (Test-Path "$h\release")) { return 0 }
    $m = Select-String -Path "$h\release" -Pattern 'JAVA_VERSION="(?:1\.)?(\d+)' | Select-Object -First 1
    if ($m) { [int]$m.Matches[0].Groups[1].Value } else { 0 }
}
if ((Get-JdkMajor $env:JAVA_HOME) -lt 17) {
    $best = Get-ChildItem (Join-Path $env:USERPROFILE '.jdks') -Directory -ErrorAction SilentlyContinue |
        Where-Object { (Get-JdkMajor $_.FullName) -ge 17 } |
        Sort-Object { Get-JdkMajor $_.FullName } -Descending | Select-Object -First 1
    if (-not $best) { throw 'No JDK 17+ found: set JAVA_HOME' }
    $env:JAVA_HOME = $best.FullName
}
Write-Host "JAVA_HOME=$env:JAVA_HOME"

Push-Location $root
try {
    if ($Skip -notcontains 'docker') {
        Write-Host '== docker (server)'
        Run $gradlew @('--no-daemon', ':server:bootJar', '-x', 'test')
        $d = Join-Path $rel 'docker'; Reset-Dir $d
        Copy-Item (Get-ChildItem server/build/libs/server-*.jar | Where-Object { $_.Name -notlike '*plain*' } | Select-Object -First 1) (Join-Path $d 'server.jar')
        @'
FROM eclipse-temurin:17-jre-noble
RUN apt-get update && apt-get install -y --no-install-recommends mysql-client && rm -rf /var/lib/apt/lists/*
COPY server.jar /app/server.jar
ENV KBACKUP_STORAGE_ROOT=/storage \
    KBACKUP_SELF_BACKUP_DIR=/backup-self \
    KBACKUP_SETTINGS_DIR=/config \
    KBACKUP_DOWNLOADS_DIR=/downloads \
    KBACKUP_LOG_DIR=/logs
VOLUME ["/storage", "/backup-self", "/config", "/logs", "/downloads"]
EXPOSE 8080 8765
ENTRYPOINT ["java", "-jar", "/app/server.jar"]
'@ | Write-Text (Join-Path $d 'Dockerfile.server')
        $c = Get-Content docker-compose.yml -Raw
        $c = $c -replace '(?s)build:\s*\r?\n\s*context: \.\s*\r?\n\s*dockerfile: server/Dockerfile', "build:`n      context: .`n      dockerfile: Dockerfile.server"
        $c = $c -replace '(?m)^(\s*)# example: - /mnt/photos/alice:/storage/alice-images', "`$1# MORE MOUNT POINTS: add one line per disk/folder, each mapped to a subfolder of /storage,`n`$1# then create a target whose folder is that subfolder name (Admin > Targets). Examples:`n`$1# - /mnt/photos/alice:/storage/alice-images`n`$1# - D:/backups/bob:/storage/bob-docs`n`$1# Or put them in docker-compose.override.yaml (already prepared next to it); compose merges both."
        Write-Text (Join-Path $d 'docker-compose.yaml') $c
        @'
# Extra mount points. Compose merges this file with docker-compose.yaml automatically.
# Each line maps a host folder to a subfolder of /storage; then create a target whose
# folder is that subfolder name (Admin > Targets). A target must live entirely on one mount.
services:
  server:
    volumes:
      - ./data/extra:/storage/extra
      # - /mnt/photos/alice:/storage/alice-images
      # - D:/backups/bob:/storage/bob-docs
'@ | Write-Text (Join-Path $d 'docker-compose.override.yaml')
        "Nothing here is deployed by the build. To deploy, copy this folder to the server and run: docker compose up -d --build`nEdit docker-compose.override.yaml in any text editor to add mount points.`nAdmin password: KBACKUP_ADMIN_PASSWORD env var, else see 'docker compose logs server'." | Write-Text (Join-Path $d 'README.txt')
    }

    if ($Skip -notcontains 'net') {
        Write-Host '== net'
        $d = Join-Path $rel 'net'; Reset-Dir $d
        Run 'dotnet' @('publish', 'dotnet-client/src/KBackup.App', '-c', 'Release', '-r', 'win-x64', '--self-contained', '-p:PublishSingleFile=true', '-o', $d)
    }

    if ($Skip -notcontains 'android') {
        Write-Host '== android'
        $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
        if (-not ($env:ANDROID_HOME -or $env:ANDROID_SDK_ROOT) -and (Test-Path $sdk)) { $env:ANDROID_HOME = $sdk }
        if ($env:ANDROID_HOME -or $env:ANDROID_SDK_ROOT) {
            $d = Join-Path $rel 'android'; Reset-Dir $d
            Run $gradlew @('--no-daemon', ':android-client:assembleRelease')
            Get-ChildItem android-client/build/outputs/apk -Recurse -Filter *.apk | Copy-Item -Destination $d
        } else { Write-Warning 'ANDROID_HOME not set: android skipped' }
    }

    if ($Skip -notcontains 'java') {
        Write-Host '== java'
        $d = Join-Path $rel 'java'; Reset-Dir $d
        Run $gradlew @('--no-daemon', ':desktop-client:distZip')
        Copy-Item desktop-client/build/distributions/*.zip $d
    }
} finally { Pop-Location }
Write-Host "Done: $rel"
