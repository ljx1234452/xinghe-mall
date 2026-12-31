[CmdletBinding()]
param([switch]$NoBrowser)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$mallUri = 'http://127.0.0.1:8819'
$mallPage = "$mallUri/live.html"
$mysqlPort = 3307

function Test-ConfigurationDirectory([string]$Directory) {
    (Test-Path -LiteralPath (Join-Path $Directory 'mysql.ini') -PathType Leaf) -and
    (Test-Path -LiteralPath (Join-Path $Directory 'mysql.properties') -PathType Leaf) -and
    (Test-Path -LiteralPath (Join-Path $Directory 'mysql-data/mysql.ibd') -PathType Leaf) -and
    (Test-Path -LiteralPath (Join-Path $Directory 'mysql-data/xinghe_mall') -PathType Container)
}

function Find-ConfigurationDirectory {
    if ($env:XINGHE_CONFIG_DIR) {
        $configured = (Resolve-Path -LiteralPath $env:XINGHE_CONFIG_DIR).Path
        if (Test-ConfigurationDirectory $configured) { return $configured }
        throw 'XINGHE_CONFIG_DIR 需要指向包含现有商城数据库及配置的目录。'
    }

    $default = Join-Path $env:LOCALAPPDATA 'XingheCommerce'
    if (Test-ConfigurationDirectory $default) { return $default }

    $packages = Join-Path $env:LOCALAPPDATA 'Packages'
    $redirected = @(Get-ChildItem -LiteralPath $packages -Directory -Filter 'OpenAI.Codex_*' -ErrorAction SilentlyContinue |
        ForEach-Object { Join-Path $_.FullName 'LocalCache/Local/XingheCommerce' } |
        Where-Object { Test-ConfigurationDirectory $_ })
    if ($redirected.Count -eq 1) { return $redirected[0] }
    if ($redirected.Count -gt 1) { throw '找到多个商城数据目录。请设置 XINGHE_CONFIG_DIR 指定要使用的目录。' }
    throw '找不到现有商城数据库。请检查 XingheCommerce 配置目录，或用 XINGHE_CONFIG_DIR 指定位置。'
}

function Find-Listener([int]$Port) {
    Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Select-Object -First 1
}

function Test-MallReady {
    try {
        $homePage = Invoke-WebRequest -Uri "$mallUri/" -UseBasicParsing -TimeoutSec 3
        if ($homePage.StatusCode -ne 200 -or $homePage.Content -notmatch '/assets/index-[^" ]+\.js') { return $false }
        $page = Invoke-WebRequest -Uri $mallPage -UseBasicParsing -TimeoutSec 3
        if ($page.StatusCode -ne 200 -or $page.Content -notmatch '/assets/live-(?!products-)[^" ]+\.js') { return $false }
        $platform = Invoke-WebRequest -Uri "$mallUri/platform.html" -UseBasicParsing -TimeoutSec 3
        if ($platform.StatusCode -ne 200 -or $platform.Content -notmatch '/assets/platform-[^" ]+\.js') { return $false }
        $orders = Invoke-WebRequest -Uri "$mallUri/orders.html" -UseBasicParsing -TimeoutSec 3
        if ($orders.StatusCode -ne 200 -or $orders.Content -notmatch '/assets/orders-[^" ]+\.js') { return $false }
        $shops = Invoke-WebRequest -Uri "$mallUri/api/shops" -UseBasicParsing -TimeoutSec 3
        return $shops.StatusCode -eq 200
    } catch {
        return $false
    }
}

function Assert-RedisSessionReady {
    try {
        $response = Invoke-WebRequest -Uri "$mallUri/api/customer/csrf" -UseBasicParsing -TimeoutSec 5
        $cookies = $response.Headers['Set-Cookie'] -join ','
        if ($response.StatusCode -eq 200 -and $cookies -match '(?:^|,\s*)SESSION=') { return }
    } catch {
        throw 'Redis 会话服务未就绪，请检查 Redis 服务和连接配置。'
    }
    throw '当前商城未启用 Redis 会话，请关闭旧版后端后重新启动。'
}

function Wait-ForMall([System.Diagnostics.Process]$Process) {
    $deadline = [DateTime]::UtcNow.AddSeconds(45)
    do {
        if (Test-MallReady) { return $true }
        if ($Process.HasExited) { break }
        Start-Sleep -Milliseconds 500
    } while ([DateTime]::UtcNow -lt $deadline)
    return $false
}

function Start-MallDatabase([string]$Configuration) {
    $ini = Join-Path $Configuration 'mysql.ini'
    $listener = Find-Listener $mysqlPort
    if ($listener) {
        $owner = Get-CimInstance Win32_Process -Filter ("ProcessId={0}" -f $listener.OwningProcess)
        $defaultIni = Join-Path $env:LOCALAPPDATA 'XingheCommerce/mysql.ini'
        $command = ([string]$owner.CommandLine).Replace('/', '\')
        if ($owner.Name -eq 'mysqld.exe' -and
            ($command.IndexOf($ini.Replace('/', '\'), [StringComparison]::OrdinalIgnoreCase) -ge 0 -or
             $command.IndexOf($defaultIni.Replace('/', '\'), [StringComparison]::OrdinalIgnoreCase) -ge 0)) {
            Write-Host 'MySQL 已运行，继续使用当前商城实例。'
            return
        }
        throw "端口 $mysqlPort 已被其他进程占用。请关闭占用程序后重试。"
    }

    $mysql = Join-Path $env:ProgramFiles 'MySQL/MySQL Server 8.4/bin/mysqld.exe'
    if (!(Test-Path -LiteralPath $mysql -PathType Leaf)) {
        $mysql = (Get-Command mysqld.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    }
    $data = Join-Path $Configuration 'mysql-data'
    $mysqlLog = Join-Path $Configuration 'mysql-error.log'
    $mysqlArguments = @(
        ('--defaults-file="{0}"' -f $ini), ('--datadir="{0}"' -f $data),
        ('--log-error="{0}"' -f $mysqlLog), '--port=3307', '--bind-address=127.0.0.1'
    )

    Write-Host '正在启动 MySQL…'
    $mysqlProcess = Start-Process -FilePath $mysql -ArgumentList $mysqlArguments `
        -WorkingDirectory $Configuration -WindowStyle Hidden -PassThru
    $deadline = [DateTime]::UtcNow.AddSeconds(45)
    do {
        if (Find-Listener $mysqlPort) { return }
        if ($mysqlProcess.HasExited) { break }
        Start-Sleep -Milliseconds 500
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "MySQL 未能启动。日志位于 $mysqlLog"
}

function Test-PackageCurrent([string]$Jar) {
    if (!(Test-Path -LiteralPath $Jar -PathType Leaf)) { return $false }
    $builtAt = (Get-Item -LiteralPath $Jar).LastWriteTimeUtc
    $inputDirectories = @(Join-Path $project 'src/main'; Join-Path $project 'frontend/src')
    $updated = Get-ChildItem -LiteralPath $inputDirectories -File -Recurse |
        Where-Object LastWriteTimeUtc -GT $builtAt | Select-Object -First 1
    if ($updated) { return $false }

    $inputFiles = 'pom.xml', 'frontend/package.json', 'frontend/package-lock.json', 'frontend/vite.config.ts',
        'frontend/tsconfig.json', 'frontend/index.html', 'frontend/live.html', 'frontend/platform.html', 'frontend/orders.html'
    foreach ($inputFile in $inputFiles) {
        if ((Get-Item -LiteralPath (Join-Path $project $inputFile)).LastWriteTimeUtc -gt $builtAt) { return $false }
    }
    return $true
}

function Ensure-Package([string]$Jar) {
    if (Test-PackageCurrent $Jar) { return }

    Write-Host '正在构建最新的商城启动包…'
    $npm = (Get-Command npm.cmd -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    $frontend = Join-Path $project 'frontend'
    if (!(Test-Path -LiteralPath (Join-Path $frontend 'node_modules/.bin/vite.cmd') -PathType Leaf)) {
        & $npm --prefix $frontend ci
        if ($LASTEXITCODE -ne 0) { throw '前端依赖安装失败。' }
    }
    & $npm --prefix $frontend run build
    if ($LASTEXITCODE -ne 0) { throw '前端构建失败。' }

    $buildDirectory = Join-Path $project 'target/launcher-build'
    Push-Location -LiteralPath $project
    try {
        & (Join-Path $project 'mvnw.cmd') "-Dxinghe.build.directory=$buildDirectory" '-DskipTests' 'clean' 'package'
        if ($LASTEXITCODE -ne 0) { throw '后端打包失败。' }
    } finally {
        Pop-Location
    }
    Copy-Item -LiteralPath (Join-Path $buildDirectory 'commerceai-0.1.0-SNAPSHOT.jar') -Destination $Jar
}

function Start-Mall {
    $listen = Find-Listener 8819
    if ($listen -and !(Test-MallReady)) {
        throw '端口 8819 上的服务未提供当前商城入口。请关闭旧版商城或占用端口的程序后重试。'
    }

    $configuration = Find-ConfigurationDirectory
    if ($listen) {
        Start-MallDatabase $configuration
        Assert-RedisSessionReady
        Write-Host '星河商城已运行。'
        return
    }

    $java = (Get-Command java.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    $target = Join-Path $project 'target'
    New-Item -Path $target -ItemType Directory -Force | Out-Null
    $jar = Join-Path $target 'commerceai-live.jar'
    Ensure-Package $jar
    Start-MallDatabase $configuration

    $settings = (Join-Path $configuration 'mysql.properties').Replace('\', '/')
    $outLog = Join-Path $target 'xinghe-live.log'
    $errLog = Join-Path $target 'xinghe-live-error.log'
    $javaArguments = @(
        '-jar', ('"{0}"' -f $jar), '--server.port=8819', '--server.address=127.0.0.1',
        '--spring.profiles.include=redis-session',
        ('"--spring.config.additional-location=file:{0}"' -f $settings),
        '--XINGHE_DB_HOST=127.0.0.1', '--XINGHE_DB_PORT=3307', '--XINGHE_DB_NAME=xinghe_mall'
    )

    Write-Host '正在启动商城后端…'
    $appProcess = Start-Process -FilePath $java -ArgumentList $javaArguments -WorkingDirectory $project -WindowStyle Hidden `
        -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru
    if (!(Wait-ForMall $appProcess)) { throw "商城未能启动。日志位于 $outLog 和 $errLog" }
    Assert-RedisSessionReady
}

$mutex = [Threading.Mutex]::new($false, 'Local\XingheMallLauncher')
$hasLock = $false
try {
    try { $hasLock = $mutex.WaitOne(0) }
    catch [Threading.AbandonedMutexException] { $hasLock = $true }
    if (!$hasLock) { throw '另一个启动窗口正在运行。' }

    Start-Mall
    Write-Host "星河商城已就绪 $mallPage"
    Write-Host "平台管理 $mallUri/platform.html"
    if (!$NoBrowser) { Start-Process $mallPage }
} catch {
    [Console]::Error.WriteLine($_.Exception.Message)
    exit 1
} finally {
    if ($hasLock) { $mutex.ReleaseMutex() }
    $mutex.Dispose()
}
