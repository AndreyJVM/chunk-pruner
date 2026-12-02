[CmdletBinding()]
param(
    # The Fabric band JAR of that version, loaded in the real client.
    [Parameter(Mandatory)]
    [string]$Jar,
    [ValidateSet('1.20.1', '1.21.1', '26.3')]
    [string]$Minecraft = '1.21.1',
    [string]$Launcher,
    [string]$ClientRoot
)

# The singleplayer screen (E2) in the real Fabric client of one Minecraft version (docs/TESTING.md,
# Singleplayer screen with the real client).
# The client loads the band JAR and the test mod testmod/screen-driver, built
# for that version, which opens the Edit World screen of a copy of the committed world of that
# version, presses the Chunk Pruner button, runs a dry run, then prunes after the vanilla world
# backup, and closes the game. The driver checks that Prune waits for a dry run, again after the
# prune, and that no button or Escape leaves the screen during a run. The script checks:
#   1. the screen opens from the Edit World button with its settings, and the dry run changes no
#      region file;
#   2. while the screen is open, the command line refuses the world (exit code 3): the Edit World
#      screen holds its session lock;
#   3. the prune makes the vanilla world backup first (its zip holds the region, entities and poi
#      files as they were before the prune), then leaves the same region, entities and poi files
#      as the command line prune of another copy, with its own backup and no journal left, and
#      the client logs the two runs and no Chunk Pruner error.
# The client opens a window on the desktop and closes it when the driver is done. The work folder
# is build/singleplayer-screen/<version>/. Works on Windows PowerShell 5.1 and on PowerShell 7;
# checked so far on Linux with Hyprland.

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

$band = (Get-VersionMatrix).bands | Where-Object { $_.compileTarget -eq $Minecraft } | Select-Object -First 1
$fabric = $band.loaders.fabric
$bandDir = Get-BandDirectory $fabric
$loaderVersion = (Get-BandProperties $fabric)['fabric_loader_version']

$work = Join-Path $ProjectRoot "build/singleplayer-screen/$Minecraft"
if (Test-Path -LiteralPath $work) { Remove-Item -LiteralPath $work -Recurse -Force }
$gameDir = Join-Path $work 'client'
$mods = Join-Path $gameDir 'mods'
$signals = Join-Path $work 'signals'
New-Item -ItemType Directory -Path $mods -Force | Out-Null

# The driver is built with the band's Gradle wrapper, against the band's Minecraft and loader.
$driverDir = Join-Path $ProjectRoot 'testmod/screen-driver'
Invoke-Gradle -ProjectDirectory $bandDir -GradleJava $fabric.gradleJava -Arguments @('-p', $driverDir, 'build', '-q', "-Pminecraft=$Minecraft")
Copy-Item -LiteralPath (Join-Path $driverDir 'build/libs/chunk-pruner-screen-driver.jar') -Destination $mods
Copy-Item -LiteralPath $Jar -Destination $mods

$source = Join-Path $ProjectRoot "core/src/test/fixtures/worlds/$Minecraft/world"
$world = Join-Path $gameDir 'saves/ScreenTest'
New-Item -ItemType Directory -Path (Split-Path -Parent $world) -Force | Out-Null
Copy-Item -LiteralPath $source -Destination $world -Recurse
$reference = Join-Path $work 'command-line'
Copy-Item -LiteralPath $source -Destination $reference -Recurse
$before = Get-StorageHashes -World $world

function Wait-Signal {
    param([hashtable]$Client, [string]$Name, [int]$Seconds)
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        $failed = Join-Path $signals 'failed'
        if (Test-Path -LiteralPath $failed) { throw "The screen driver stopped: $(Get-Content -LiteralPath $failed -Raw)" }
        $file = Join-Path $signals $Name
        if (Test-Path -LiteralPath $file) { return [string](Get-Content -LiteralPath $file -Raw) }
        if (-not (Test-RealClientRunning -Client $Client)) { throw "The real client stopped before '$Name'." }
        Start-Sleep -Milliseconds 500
    }
    throw "The screen driver did not reach '$Name' within $Seconds s."
}

function Invoke-Cli {
    param([string[]]$Arguments)
    $result = Invoke-NativeCapture -FilePath $javaExe -Arguments (@('-jar', $Jar) + $Arguments)
    $shown = ($Arguments -join ' ').Replace($ProjectRoot + [IO.Path]::DirectorySeparatorChar, '')
    Write-Host "  java -jar $(Split-Path -Leaf $Jar) $shown -> exit $($result.Code)"
    return $result
}

$results = @()
$client = Start-RealClient -Launcher $launcherPath -Root $clientRoot -Version "fabric:${Minecraft}:$loaderVersion" -JavaExe $javaExe `
    -Name 'Player' -GameDir $gameDir -JvmArgs @(
        # The driver stays in the menus and never loads the world, so the game needs less memory.
        '-Xmx1G', '-Dchunkpruner.driver.world=ScreenTest', "-Dchunkpruner.driver.signals=$signals")
try {
    # The first run of the Fabric version installs it before the game starts.
    $opened = Wait-Signal -Client $client -Name 'screen-open' -Seconds 600
    if ($opened -notmatch 'Settings from config[\\/]chunkpruner\.json') { throw "The screen opened without its settings: $opened" }
    Write-Host "  screen: $(($opened -split "`n" | Where-Object { $_ } | Select-Object -First 1))"
    $dry = Wait-Signal -Client $client -Name 'dry-run-done' -Seconds 300
    if ($dry -notmatch 'A prune would remove') { throw "The dry run on the screen ended with: $dry" }
    Write-Host "  dry run: $(($dry -split "`n" | Where-Object { $_ -match 'A prune would remove' } | Select-Object -First 1))"
    Compare-Hashes -Expected $before -Actual (Get-StorageHashes -World $world) -What 'after the dry run on the screen'
    $results += 'screen: the Edit World button opens it, and its dry run changes no region, entities or poi file'

    $refused = Invoke-Cli -Arguments @('--world', $world, '--dry-run')
    if ($refused.Code -ne 3 -or $refused.Output -notmatch 'is open in another program') {
        throw "With the Chunk Pruner screen open, the command line answered exit code $($refused.Code): $($refused.Output)"
    }
    $results += 'lock: with the screen open, the command line refuses the world with exit code 3'

    Set-Content -LiteralPath (Join-Path $signals 'go-prune') -Value '' -Encoding ascii
    $pruned = Wait-Signal -Client $client -Name 'prune-done' -Seconds 300
    if ($pruned -notmatch 'Removed .* unvisited chunks .* Backup in ' -or $pruned -match 'last step failed') {
        throw "The prune on the screen ended with: $pruned"
    }
    $summary = ($pruned -split "`n" | Where-Object { $_ -match '^Removed ' } | Select-Object -First 1)
    Write-Host "  prune: $summary"
    Wait-Signal -Client $client -Name 'closed' -Seconds 60 | Out-Null
    $game = Get-Process -Id $client.GamePid -ErrorAction SilentlyContinue
    if ($game -and -not $game.WaitForExit(60000)) { throw 'The real client did not stop within a minute of closing its screens.' }
    $client.Launcher.WaitForExit(30000) | Out-Null
    $crashes = @(Get-ChildItem -LiteralPath (Join-Path $gameDir 'crash-reports') -File -ErrorAction SilentlyContinue)
    if ($crashes.Count -gt 0) { throw "The real client wrote a crash report: $($crashes[0].Name)" }
    $clientLog = Get-RealClientLog -Client $client
    # Without the lines of the two runs, the log was not read and holds no proof of anything.
    $runs = @($clientLog -split "`r?`n" | Where-Object { $_ -match 'Chunk Pruner: .* Report: ' })
    if ($runs.Count -ne 2) { throw "The client log has $($runs.Count) Chunk Pruner run lines, not the dry run and the prune." }
    $modErrors = @($clientLog -split "`r?`n" | Where-Object { $_ -match '/ERROR\]' -and $_ -match 'Chunk Pruner|chunkpruner' })
    if ($modErrors.Count -gt 0) { throw "The real client logged Chunk Pruner errors:`n$($modErrors -join "`n")" }
    $client = $null
} finally {
    if ($client) { Stop-RealClientProcess -Client $client }
}

$cli = Invoke-Cli -Arguments @('--world', $reference)
if ($cli.Code -ne 0) { throw "The command line prune of the reference copy failed: $($cli.Output)" }
Compare-Hashes -Expected (Get-StorageHashes -World $reference) -Actual (Get-StorageHashes -World $world) -What 'the screen prune against the command line prune'
if (Test-Path -LiteralPath (Join-Path $world 'chunkpruner/journal.json')) { throw 'The prune on the screen left its journal.' }
$worldBackups = @(Get-ChildItem -LiteralPath (Join-Path $gameDir 'backups') -File -Filter '*.zip' -ErrorAction SilentlyContinue)
if ($worldBackups.Count -ne 1) { throw "The vanilla world backup made $($worldBackups.Count) zip files in the client's backups folder." }
# A backup made after the prune started would hold pruned files.
$unzipped = Join-Path $work 'world-backup'
Expand-Archive -LiteralPath $worldBackups[0].FullName -DestinationPath $unzipped
Compare-Hashes -Expected $before -Actual (Get-StorageHashes -World (Join-Path $unzipped 'ScreenTest')) -What 'the vanilla world backup against the world before the prune'
$restore = @(Get-ChildItem -LiteralPath (Join-Path $world 'chunkpruner/backups') -Recurse -File -Filter 'restore.txt' -ErrorAction SilentlyContinue)
if ($restore.Count -ne 1) { throw "The prune on the screen left $($restore.Count) backups with a restore.txt." }
$results += "prune: after the world backup ($($worldBackups[0].Name), files as before the prune), $summary; the region, entities and poi files are those of a command line prune, with a backup and no journal"

$screenshots = Join-Path $gameDir 'screenshots'
foreach ($shot in 'chunkpruner-edit-world.png', 'chunkpruner-dry-run.png', 'chunkpruner-prune.png') {
    if (-not (Test-Path -LiteralPath (Join-Path $screenshots $shot) -PathType Leaf)) { throw "The screen driver took no screenshot $shot." }
}
Write-Host "Screenshots: $screenshots"
Write-Host 'Singleplayer screen checks:' -ForegroundColor Green
$results | ForEach-Object { Write-Host "  $_" -ForegroundColor Green }
