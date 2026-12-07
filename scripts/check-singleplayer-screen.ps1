[CmdletBinding()]
param(
    # The band JAR of that version and loader, loaded in the real client.
    [Parameter(Mandatory)]
    [string]$Jar,
    [ValidateSet('1.20.1', '1.21.1', '26.3')]
    [string]$Minecraft = '1.21.1',
    [ValidateSet('fabric', 'forge', 'neoforge')]
    [string]$Loader = 'fabric',
    # A large normal-terrain world of that version (the world folder, with level.dat), whose prune
    # lasts long enough for the progress bar and its text to show. Defaults to the
    # build/benchmark/world-<version>-<side>/server/world of the smallest side of 16 or more whose
    # generation by scripts/make-benchmark-world.ps1 finished (its complete.txt).
    [string]$LargeWorld,
    [string]$Launcher,
    [string]$ClientRoot
)

# The singleplayer screen (E2) and a startup run of the integrated server (E1) in the real client of
# one Minecraft version and loader (docs/TESTING.md, Singleplayer screen with the real client).
# The client loads the band JAR and the test mod testmod/screen-driver, built for that version and
# loader, which works through four worlds and closes the game (see ScreenDriver). The script checks:
#   1. ScreenTest, a copy of the committed world: the screen opens from the Edit World button with
#      its settings, the dry run changes no region file, the command line refuses the world while
#      the screen is open (exit code 3), and the prune after the vanilla world backup leaves the
#      files of a command line prune, a backup and no journal; the backup zip holds the world as it
#      was before the prune;
#   2. Progress, a copy of the large world: with the client's backups folder read-only, the world
#      backup fails and nothing changes; then "I know what I'm doing!" with backup off in the config
#      prunes without any backup, the progress bar and its text show during the prune (the driver
#      finds the bar's pixels in its screenshot), and the files are those of a command line prune;
#   3. Interrupted, a copy of the committed world whose prune was killed after its first region:
#      the screen says the world holds an interrupted prune, and a dry run finishes that prune,
#      leaving the files of an uninterrupted prune and no journal;
#   4. Startup, a copy of the committed world opened as the world list does, with auto-prune on in
#      the config: the integrated server prunes it before the first line it logs once its levels
#      exist, as a command line prune would;
# and that the client logs the six runs and no Chunk Pruner error. The client opens a window on the
# desktop and closes it when the driver is done. The work folder is
# build/singleplayer-screen/<version>-<loader>/. Works on Windows PowerShell 5.1 and on PowerShell 7;
# checked so far on Linux with Hyprland.

$transcribing = $false
$partial = $null
. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'vanilla-server.ps1')
. (Join-Path $PSScriptRoot 'real-client.ps1')

$settings = Get-FixtureVersion $Minecraft
$javaExe = Get-JavaExe -Version $settings.Java
if (-not (Test-Path -LiteralPath $Jar -PathType Leaf)) { throw "No JAR at $Jar." }
$Jar = (Resolve-Path -LiteralPath $Jar).Path
$help = Invoke-NativeCapture -FilePath $javaExe -Arguments @('-jar', $Jar, '--help')
if ($help.Code -ne 0) { throw "java -jar $Jar --help answered exit code $($help.Code): $($help.Output)" }
$launcherPath = Get-PortableMc -Launcher $Launcher
$clientRoot = Get-ClientRoot -ClientRoot $ClientRoot

$matrix = Get-VersionMatrix
$band = $matrix.bands | Where-Object { $_.compileTarget -eq $Minecraft } | Select-Object -First 1
$loaderConfig = $band.loaders.$Loader
if (-not $loaderConfig) { throw "The $Minecraft band has no $Loader loader." }
$bandDir = Get-BandDirectory $loaderConfig
$bandProps = Get-BandProperties $loaderConfig
switch ($Loader) {
    'fabric' { $version = "fabric:${Minecraft}:$($bandProps['fabric_loader_version'])"; $driverProject = '' }
    'forge' {
        $version = "forge::$Minecraft-$($bandProps['forge_version'])"
        $driverProject = if ($Minecraft -eq '26.3') { 'forge-26.3' } else { 'forge' }
    }
    'neoforge' { $version = "neoforge::$($bandProps['neo_version'])"; $driverProject = 'neoforge' }
}

if (-not $LargeWorld) {
    # A larger world only makes the copies longer.
    $LargeWorld = @(Get-ChildItem -LiteralPath (Join-Path $ProjectRoot 'build/benchmark') -Directory -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match "^world-$([regex]::Escape($Minecraft))-(\d+)$" -and [int]$Matches[1] -ge 16 } |
        # A world whose generation stopped part way has no complete.txt and may prune too fast.
        Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'complete.txt') } |
        Sort-Object { [int]($_.Name -replace '^.*-', '') } |
        Select-Object -First 1 | ForEach-Object { Join-Path $_.FullName 'server/world' })
    if (-not $LargeWorld) { throw "No finished large world for ${Minecraft}: pass -LargeWorld or run scripts/make-benchmark-world.ps1 -Minecraft $Minecraft -Side 16 until it ends." }
}
if (-not (Test-Path -LiteralPath (Join-Path $LargeWorld 'level.dat'))) { throw "No level.dat in $LargeWorld." }

function Set-FolderWritable {
    # A world backup into a folder the game cannot write to fails with an I/O error.
    param([string]$Path, [bool]$Writable)
    if ($OnWindows) {
        $who = "$env:USERDOMAIN\$env:USERNAME"
        if ($Writable) { & icacls $Path /remove:d $who | Out-Null } else { & icacls $Path /deny "${who}:(OI)(CI)(W)" | Out-Null }
    } else {
        & chmod $(if ($Writable) { '755' } else { '555' }) $Path
    }
    if ($LASTEXITCODE -ne 0) { throw "Could not change the rights on $Path." }
    if (-not $Writable) {
        # Root, for one, writes to a read-only folder: the world backup would then not fail.
        $probe = Join-Path $Path 'write-probe'
        $written = $true
        # Only a refused write proves the rights; any other failure stops the check.
        try { Set-Content -LiteralPath $probe -Value '' -ErrorAction Stop } catch [System.UnauthorizedAccessException] { $written = $false }
        if ($written) {
            Remove-Item -LiteralPath $probe -Force
            throw "$Path is still writable for this user, so the world backup cannot be made to fail (run the check as a normal user)."
        }
    }
}

$work = Join-Path $ProjectRoot "build/singleplayer-screen/$Minecraft-$Loader"
$gameDir = Join-Path $work 'client'
$backupsDir = Join-Path $gameDir 'backups'
if (Test-Path -LiteralPath $backupsDir) { Set-FolderWritable -Path $backupsDir -Writable $true }
if (Test-Path -LiteralPath $work) { Remove-Item -LiteralPath $work -Recurse -Force }
$mods = Join-Path $gameDir 'mods'
$saves = Join-Path $gameDir 'saves'
$signals = Join-Path $work 'signals'
New-Item -ItemType Directory -Path $mods, $saves, $backupsDir -Force | Out-Null
# The script log is part of the proof; the trap closes it when a check fails, then lets the error go.
$scriptLog = Join-Path $work 'script.log'
Start-Transcript -LiteralPath $scriptLog | Out-Null
$transcribing = $true
# A trap covers the whole script, also the checks above that fail before the transcript starts.
trap {
    $reason = ($_ | Out-String) + $_.ScriptStackTrace
    if ($transcribing) {
        # The reason goes in the log before it closes: the console alone loses it.
        Write-Host $reason
        Stop-Transcript | Out-Null
    }
    # A run that fails while it writes its proof says why in the folder it leaves.
    if ($partial -and (Test-Path -LiteralPath $partial)) {
        Copy-Item -LiteralPath $scriptLog -Destination $partial -Force -ErrorAction SilentlyContinue
        Set-Content -LiteralPath (Join-Path $partial 'failed.txt') -Value $reason -Encoding utf8 -ErrorAction SilentlyContinue
    }
    break
}

# The driver is built with the band's Gradle wrapper, against the band's Minecraft and loader.
$driverDir = Join-Path $ProjectRoot 'testmod/screen-driver'
if ($driverProject) { $driverDir = Join-Path $driverDir $driverProject }
Invoke-Gradle -ProjectDirectory $bandDir -GradleJava $loaderConfig.gradleJava -Arguments @('-p', $driverDir, 'build', '-q', "-Pminecraft=$Minecraft")
Copy-Item -LiteralPath (Join-Path $driverDir 'build/libs/chunk-pruner-screen-driver.jar') -Destination $mods
Copy-Item -LiteralPath $Jar -Destination $mods
# The test sources of the core hold the tool that interrupts a prune.
$coreDir = Join-Path $ProjectRoot 'core'
Invoke-Gradle -ProjectDirectory $coreDir -GradleJava $matrix.core.gradleJava -Arguments @('writeFixtureClasspath', '-q')
$classpath = (Get-Content -LiteralPath (Join-Path $coreDir 'build/fixture-classpath.txt') -Raw).Trim()

function Copy-World {
    param([string]$From, [string]$To)
    Copy-Item -LiteralPath $From -Destination $To -Recurse
    foreach ($left in 'session.lock', 'chunkpruner') {
        $path = Join-Path $To $left
        if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Recurse -Force }
    }
}

function Invoke-Cli {
    param([string[]]$Arguments)
    $result = Invoke-NativeCapture -FilePath $javaExe -Arguments (@('-jar', $Jar) + $Arguments)
    $shown = ($Arguments -join ' ').Replace($ProjectRoot + [IO.Path]::DirectorySeparatorChar, '')
    Write-Host "  java -jar $(Split-Path -Leaf $Jar) $shown -> exit $($result.Code)"
    return $result
}

function Write-ClientConfig {
    # Auto-prune is on for the Startup world (E1); the screen does not use it.
    param([bool]$Backup)
    $config = @{ backup = $Backup; autoPrune = @{ enabled = $true; intervalDays = 7; mode = 'prune' } }
    New-Item -ItemType Directory -Path (Join-Path $gameDir 'config') -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $gameDir 'config/chunkpruner.json') -Value ($config | ConvertTo-Json) -Encoding ascii
}

function Get-ClientTail {
    $latest = Join-Path $gameDir 'logs/latest.log'
    $text = if (-not (Test-Path -LiteralPath $latest)) { 'It wrote no logs/latest.log.' } else {
        try { "End of its log:`n" + ((Get-Content -LiteralPath $latest -Tail 15 -ErrorAction Stop) -join "`n") }
        catch { "Its log could not be read: $($_.Exception.Message)" }
    }
    # A JVM crash or a game that dies before its first log line leaves the cause in the launcher's output only.
    $tail = foreach ($name in 'launcher.out.log', 'launcher.err.log') {
        $file = Join-Path $gameDir $name
        if (Test-Path -LiteralPath $file) { "${name}:"; Get-Content -LiteralPath $file -Tail 15 }
    }
    return "$text`nEnd of the launcher output:`n" + ($tail -join "`n")
}

function Assert-DriverRunning {
    param([string]$Name)
    $failed = Join-Path $signals 'failed'
    if (Test-Path -LiteralPath $failed) { throw "The screen driver stopped before '$Name': $(Get-Content -LiteralPath $failed -Raw)" }
}

# The driver gives each of its waits 5 minutes and names the one that fails; the script waits
# longer, so it only times out when the game itself stops answering.
function Wait-Signal {
    param([hashtable]$Client, [string]$Name, [int]$Seconds = 1200)
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        Assert-DriverRunning -Name $Name
        $file = Join-Path $signals $Name
        if (Test-Path -LiteralPath $file) { return [string](Get-Content -LiteralPath $file -Raw) }
        if (-not (Test-RealClientRunning -Client $Client)) {
            # The driver may have written its reason just before the game stopped.
            Assert-DriverRunning -Name $Name
            $crash = Get-ChildItem -LiteralPath (Join-Path $gameDir 'crash-reports') -File -ErrorAction SilentlyContinue | Select-Object -First 1
            $crashText = if ($crash) { "crash report $($crash.Name)" } else { 'no crash report' }
            throw "The real client stopped before '$Name' ($crashText). $(Get-ClientTail)"
        }
        Start-Sleep -Milliseconds 500
    }
    throw "The screen driver did not reach '$Name' within $Seconds s. $(Get-ClientTail)"
}

function Send-GoAhead {
    param([string]$Name)
    Set-Content -LiteralPath (Join-Path $signals $Name) -Value '' -Encoding ascii
}

function Get-FirstLine {
    param([string]$Text, [string]$Pattern)
    return ($Text -split "`n" | Where-Object { $_ -match $Pattern } | Select-Object -First 1)
}

function Get-WorldBackups {
    return @(Get-ChildItem -LiteralPath $backupsDir -File -Filter '*.zip' -ErrorAction SilentlyContinue)
}

$source = Join-Path $ProjectRoot "core/src/test/fixtures/worlds/$Minecraft/world"
$world = Join-Path $saves 'ScreenTest'
Copy-World -From $source -To $world
$before = Get-StorageHashes -World $world
$reference = Join-Path $work 'command-line'
Copy-World -From $source -To $reference
$cli = Invoke-Cli -Arguments @('--world', $reference)
if ($cli.Code -ne 0) { throw "The command line prune of the reference copy failed: $($cli.Output)" }
$referenceSummary = Get-FirstLine -Text $cli.Output -Pattern '^Removed '
$referenceHashes = Get-StorageHashes -World $reference

Write-Host "  copying the large world $LargeWorld"
$large = Join-Path $saves 'Progress'
Copy-World -From $LargeWorld -To $large
$largeBefore = Get-StorageHashes -World $large
$largeReference = Join-Path $work 'command-line-large'
Copy-World -From $LargeWorld -To $largeReference
$noBackupConfig = Join-Path $work 'no-backup.json'
Set-Content -LiteralPath $noBackupConfig -Value '{ "backup": false }' -Encoding ascii
$cli = Invoke-Cli -Arguments @('--world', $largeReference, '--config', $noBackupConfig)
if ($cli.Code -ne 0) { throw "The command line prune of the large reference copy failed: $($cli.Output)" }
$largeReferenceHashes = Get-StorageHashes -World $largeReference
# A copy of the large world takes gigabytes; its hashes are all the checks need.
Remove-Item -LiteralPath $largeReference -Recurse -Force

$interrupted = Join-Path $saves 'Interrupted'
Copy-World -From $source -To $interrupted
$tool = Invoke-NativeCapture -FilePath $javaExe -Arguments @('-cp', $classpath, 'fr.palawi.chunkpruner.core.fixture.FixturePruneTool', 'interrupt', $interrupted)
if ($tool.Code -ne 0) { throw "The prune of the Interrupted world was not left interrupted: $($tool.Output)" }
$startupWorld = Join-Path $saves 'Startup'
Copy-World -From $source -To $startupWorld
Write-ClientConfig -Backup $true

$results = @()
$client = Start-RealClient -Launcher $launcherPath -Root $clientRoot -Version $version -JavaExe $javaExe `
    -Name 'Player' -GameDir $gameDir -JvmArgs @('-Xmx2G', "-Dchunkpruner.driver.signals=$signals")
try {
    $opened = Wait-Signal -Client $client -Name 'screen-open'
    if ($opened -notmatch 'Settings from config[\\/]chunkpruner\.json') { throw "The screen opened without its settings: $opened" }
    Write-Host "  screen: $(Get-FirstLine -Text $opened -Pattern '\S')"
    $dry = Wait-Signal -Client $client -Name 'dry-run-done'
    if ($dry -notmatch 'A prune would remove') { throw "The dry run on the screen ended with: $dry" }
    Write-Host "  dry run: $(Get-FirstLine -Text $dry -Pattern 'A prune would remove')"
    Compare-Hashes -Expected $before -Actual (Get-StorageHashes -World $world) -What 'after the dry run on the screen'
    $results += 'screen: the Edit World button opens it, and its dry run changes no region, entities or poi file'

    $refused = Invoke-Cli -Arguments @('--world', $world, '--dry-run')
    if ($refused.Code -ne 3 -or $refused.Output -notmatch 'is open in another program') {
        throw "With the Chunk Pruner screen open, the command line answered exit code $($refused.Code): $($refused.Output)"
    }
    $results += 'lock: with the screen open, the command line refuses the world with exit code 3'

    Send-GoAhead 'go-prune'
    $pruned = Wait-Signal -Client $client -Name 'prune-done'
    if ($pruned -notmatch 'Removed .* unvisited chunks .* Backup in ' -or $pruned -match 'last step failed') {
        throw "The prune on the screen ended with: $pruned"
    }
    $summary = Get-FirstLine -Text $pruned -Pattern '^Removed '
    Write-Host "  prune: $summary"

    $largeDry = Wait-Signal -Client $client -Name 'large-dry-run-done'
    if ($largeDry -notmatch 'A prune would remove') { throw "The dry run of the large world ended with: $largeDry" }
    Set-FolderWritable -Path $backupsDir -Writable $false
    Send-GoAhead 'go-backup-fails'
    $failedBackup = Wait-Signal -Client $client -Name 'backup-failed'
    Set-FolderWritable -Path $backupsDir -Writable $true
    if ($failedBackup -notmatch 'The world backup failed, so nothing was pruned') { throw "After the failed world backup, the screen says: $failedBackup" }
    Compare-Hashes -Expected $largeBefore -Actual (Get-StorageHashes -World $large) -What 'after the failed world backup'
    if (Test-Path -LiteralPath (Join-Path $large 'chunkpruner/journal.json')) { throw 'The failed world backup left a journal.' }
    if ((Get-WorldBackups).Count -ne 1) { throw "After the failed world backup, the backups folder holds $((Get-WorldBackups).Count) zip files, not 1." }
    $results += 'failed world backup: the screen says nothing was pruned, Prune stays on, and no file, journal or zip changed'

    Write-ClientConfig -Backup $false
    Send-GoAhead 'go-skip'
    $skipped = Wait-Signal -Client $client -Name 'skip-done'
    Write-ClientConfig -Backup $true
    Send-GoAhead 'go-interrupted'
    if ($skipped -notmatch 'Removed .* unvisited chunks .* No backup was made\.') { throw "The prune without a world backup ended with: $skipped" }
    $bar = Get-FirstLine -Text $skipped -Pattern '^bar: '
    if ($bar -notmatch '^bar: (\d+) of (\d+) regions, drawn in the screenshot, with the text of its widget at (\d+) of (\d+)') {
        throw "The progress bar of the large world's prune and its text were not seen ($bar)."
    }
    # The text, rebuilt once a second, may lag behind the bar but never runs ahead of it.
    if ($Matches[4] -ne $Matches[2] -or [long]$Matches[3] -lt 1 -or [long]$Matches[3] -gt [long]$Matches[1]) {
        throw "The progress text does not match the bar ($bar)."
    }
    Write-Host "  prune without backup: $(Get-FirstLine -Text $skipped -Pattern '^Removed ')"
    Write-Host "  progress $bar"

    $unfinished = Wait-Signal -Client $client -Name 'interrupted-open'
    if ($unfinished -notmatch 'This world holds an interrupted prune') { throw "The screen of the Interrupted world says: $unfinished" }
    $resumed = Wait-Signal -Client $client -Name 'resumed-done'
    if ($resumed -notmatch 'An interrupted prune was finished first: Removed ') { throw "The dry run of the Interrupted world ended with: $resumed" }
    Write-Host "  resumed: $(Get-FirstLine -Text $resumed -Pattern 'finished first')"

    Wait-Signal -Client $client -Name 'startup-joined' | Out-Null
    Wait-Signal -Client $client -Name 'closed' -Seconds 60 | Out-Null
    $game = Get-Process -Id $client.GamePid -ErrorAction SilentlyContinue
    if ($game -and -not $game.WaitForExit(60000)) { throw 'The real client did not stop within a minute of the driver closing it.' }
    if (-not $client.Launcher.WaitForExit(30000)) { throw 'The launcher did not stop within 30 seconds of the game.' }
    $crashes = @(Get-ChildItem -LiteralPath (Join-Path $gameDir 'crash-reports') -File -ErrorAction SilentlyContinue)
    if ($crashes.Count -gt 0) { throw "The real client wrote a crash report: $($crashes[0].Name)" }
    $clientLog = Get-RealClientLog -Client $client
    $client = $null
} finally {
    if ($client) { Stop-RealClientProcess -Client $client }
    if (Test-Path -LiteralPath $backupsDir) {
        try { Set-FolderWritable -Path $backupsDir -Writable $true } catch { Write-Warning $_.Exception.Message }
    }
}

$logLines = @($clientLog -split "`r?`n")
# Without the lines of the six runs, the log was not read and holds no proof of anything.
$runs = @($logLines | Where-Object { $_ -match 'Chunk Pruner: .* Report: ' })
if ($runs.Count -ne 6) { throw "The client log has $($runs.Count) Chunk Pruner run lines, not 6 (two on ScreenTest and Progress, one on Interrupted and Startup)." }
# An error the game or the loader logs names the mod only in the frames of its stack trace.
$modErrors = @($logLines | Where-Object {
        ($_ -match '/ERROR\]' -and $_ -match 'Chunk Pruner|chunkpruner') -or
        $_ -match '^\s+at \S*fr\.palawi\.chunkpruner\.(?!driver\.)' -or
        $_ -match "Couldn't load chunk|invalid sector|is truncated|stream is missing|invalid chunk stream|wrong location"
    })
if ($modErrors.Count -gt 0) { throw "The real client logged Chunk Pruner or chunk read errors:`n$($modErrors -join "`n")" }

Compare-Hashes -Expected $referenceHashes -Actual (Get-StorageHashes -World $world) -What 'the screen prune against the command line prune'
if (Test-Path -LiteralPath (Join-Path $world 'chunkpruner/journal.json')) { throw 'The prune on the screen left its journal.' }
$worldBackups = @(Get-WorldBackups)
if ($worldBackups.Count -ne 1 -or $worldBackups[0].Name -notmatch '_ScreenTest\.zip$') {
    throw "The client's backups folder holds $($worldBackups.Count) zip files, not the one of ScreenTest."
}
# A backup made after the prune started would hold pruned files.
$unzipped = Join-Path $work 'world-backup'
Expand-Archive -LiteralPath $worldBackups[0].FullName -DestinationPath $unzipped
Compare-Hashes -Expected $before -Actual (Get-StorageHashes -World (Join-Path $unzipped 'ScreenTest')) -What 'the vanilla world backup against the world before the prune'
$restore = @(Get-ChildItem -LiteralPath (Join-Path $world 'chunkpruner/backups') -Recurse -File -Filter 'restore.txt' -ErrorAction SilentlyContinue)
if ($restore.Count -ne 1) { throw "The prune on the screen left $($restore.Count) backups with a restore.txt." }
$results += "prune: after the world backup ($($worldBackups[0].Name), files as before the prune), $summary; the region, entities and poi files are those of a command line prune, with a backup and no journal"

Compare-Hashes -Expected $largeReferenceHashes -Actual (Get-StorageHashes -World $large) -What 'the prune without a world backup against the command line prune'
foreach ($left in 'chunkpruner/journal.json', 'chunkpruner/backups') {
    if (Test-Path -LiteralPath (Join-Path $large $left)) { throw "The prune without a world backup left $left." }
}
Remove-Item -LiteralPath $large -Recurse -Force
$results += "I know what I'm doing: no world backup and no backup of its own, the files of a command line prune, and the progress $bar"

Compare-Hashes -Expected $referenceHashes -Actual (Get-StorageHashes -World $interrupted) -What 'the finished interrupted prune against the command line prune'
if (Test-Path -LiteralPath (Join-Path $interrupted 'chunkpruner/journal.json')) { throw 'The finished interrupted prune left its journal.' }
$results += 'interrupted prune: the screen says so, and its dry run finishes the prune with the files of an uninterrupted one and no journal'

function Get-LineIndex {
    param([string[]]$Lines, [string]$Pattern)
    for ($i = 0; $i -lt $Lines.Count; $i++) {
        if ($Lines[$i] -match $Pattern) { return $i }
    }
    return -1
}

# E1: the integrated server starts, prunes, and only then loads the levels.
$serverStart = Get-LineIndex -Lines $logLines -Pattern 'Starting integrated minecraft server'
$e1Start = Get-LineIndex -Lines $logLines -Pattern 'Chunk Pruner: pruning for auto-prune before the world loads'
$e1Done = Get-LineIndex -Lines $logLines -Pattern 'Chunk Pruner: Removed .* Report: .*Startup'
# The first line the game logs once it has created the levels; it logs nothing while it creates them.
$levelLine = if ($Minecraft -eq '26.3') { 'Loading \d+ persistent chunks' } else { 'Preparing start region for dimension' }
$levels = Get-LineIndex -Lines $logLines -Pattern $levelLine
if ($serverStart -lt 0 -or $e1Start -le $serverStart -or $e1Done -le $e1Start -or $levels -le $e1Done) {
    throw "The client log does not show the integrated server pruning before it loads the levels (lines $serverStart, $e1Start, $e1Done, $levels)."
}
$e1Summary = ($logLines[$e1Done] -replace '^.*Chunk Pruner: ', '') -replace ' Report: .*$', ''
if ($e1Summary -ne $referenceSummary) { throw "The startup prune says '$e1Summary', the command line prune '$referenceSummary'." }
if (-not (Test-Path -LiteralPath (Join-Path $startupWorld 'chunkpruner/auto-prune.json'))) { throw 'The startup prune did not record its auto-prune run.' }
# The game rewrites the chunks it loads, so the files cannot match the reference by hash.
$gone = Invoke-NativeCapture -FilePath $javaExe -Arguments @('-cp', $classpath, 'fr.palawi.chunkpruner.core.fixture.FixturePruneTool', 'startup-pruned', $source, $reference, $startupWorld)
if ($gone.Code -ne 0) { throw "The region files of the Startup world do not show the startup prune: $($gone.Output)" }
$restoreFiles = @(Get-ChildItem -LiteralPath (Join-Path $startupWorld 'chunkpruner/backups') -Recurse -Filter 'restore.txt' -File -ErrorAction SilentlyContinue)
if ($restoreFiles.Count -ne 1) { throw "The startup prune left $($restoreFiles.Count) backups with a restore.txt, not 1." }
$results += "integrated server startup: auto-prune prunes the Startup world before its levels load, as the command line does ($e1Summary), with its backup; $($gone.Output.Trim())"

$screenshots = Join-Path $gameDir 'screenshots'
$shots = 'edit-world', 'dry-run', 'backup-prompt', 'prune', 'large-dry-run', 'backup-failed', 'backup-prompt-no-backup',
    'progress-large', 'no-backup', 'interrupted', 'resumed', 'startup-world'
foreach ($shot in $shots) {
    if (-not (Test-Path -LiteralPath (Join-Path $screenshots "chunkpruner-$shot.png") -PathType Leaf)) { throw "The screen driver took no screenshot chunkpruner-$shot.png." }
}
# The next run on this version and loader starts by deleting its work folder: the proof of a
# passed run is kept apart, with the screenshots of each screen state and the checks.
# A JAR keeps its name from one build to the next: the proof says which file and which code it checked.
$jarHash = (Get-FileHash -LiteralPath $Jar -Algorithm SHA256).Hash.ToLowerInvariant()
$commit = & git -C $ProjectRoot rev-parse HEAD
if ($LASTEXITCODE -ne 0) { throw 'git rev-parse failed, so the proof cannot name the commit it checked.' }
$changed = @(& git -C $ProjectRoot status --porcelain).Count
if ($LASTEXITCODE -ne 0) { throw 'git status failed, so the proof cannot say whether the worktree was clean.' }
$proof = Join-Path $ProjectRoot ("build/singleplayer-screen-proof/{0}-{1}-{2}" -f $Minecraft, $Loader, (Get-Date -Format 'yyyyMMdd-HHmmss'))
# The folder gets its final name only once it holds everything, script log included.
$partial = "$proof.partial"
New-Item -ItemType Directory -Path $partial -Force | Out-Null
foreach ($shot in $shots) { Copy-Item -LiteralPath (Join-Path $screenshots "chunkpruner-$shot.png") -Destination $partial }
$header = @(
    "Singleplayer screen checks on $Minecraft $Loader ($version)",
    "JAR $(Split-Path -Leaf $Jar), SHA-256 $jarHash, last written $((Get-Item -LiteralPath $Jar).LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss'))",
    "Commit $($commit.Trim()), $changed changed or untracked files in the worktree"
)
Set-Content -LiteralPath (Join-Path $partial 'checks.txt') -Value ($header + $results) -Encoding utf8
Set-Content -LiteralPath (Join-Path $partial 'client.log') -Value $clientLog -Encoding utf8
Write-Host "Singleplayer screen checks on $Minecraft $Loader ($version):" -ForegroundColor Green
$results | ForEach-Object { Write-Host "  $_" -ForegroundColor Green }
Stop-Transcript | Out-Null
$transcribing = $false
Copy-Item -LiteralPath $scriptLog -Destination $partial
Rename-Item -LiteralPath $partial -NewName (Split-Path -Leaf $proof)
Write-Host "Proof: $proof"
