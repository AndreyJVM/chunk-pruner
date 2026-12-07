[CmdletBinding()]
param(
    [string]$Launcher,
    [string]$ClientRoot
)

# Runs scripts/check-singleplayer-screen.ps1 on every Minecraft version and loader of the version
# matrix, one client after the other, with the band JARs already built (build-all-version-bands.ps1)
# and the large world of each version that check-singleplayer-screen.ps1 takes by default. Fails if
# any of them fails. Works on Windows PowerShell 5.1 and on PowerShell 7.

. (Join-Path $PSScriptRoot 'common.ps1')

$screenScript = Join-Path $PSScriptRoot 'check-singleplayer-screen.ps1'
$modVersion = (Get-ModProperties)['mod_version']
$results = New-Object System.Collections.Generic.List[object]

foreach ($band in (Get-VersionMatrix).bands) {
    foreach ($loaderName in (Get-LoaderNames $band)) {
        $loader = $band.loaders.$loaderName
        $jar = Join-Path (Get-BandDirectory $loader) "build/libs/$($loader.artifact)-$modVersion.jar"
        $screenArgs = @{ Jar = $jar; Minecraft = $band.compileTarget; Loader = $loaderName }
        if ($Launcher) { $screenArgs.Launcher = $Launcher }
        if ($ClientRoot) { $screenArgs.ClientRoot = $ClientRoot }
        $started = Get-Date
        try {
            & $screenScript @screenArgs
            $status = 'PASS'
            $detail = 'all checks'
        } catch {
            $status = 'FAIL'
            $detail = $_.Exception.Message
        }
        $seconds = [int]((Get-Date) - $started).TotalSeconds
        $results.Add([pscustomobject]@{ Minecraft = $band.compileTarget; Loader = $loaderName; Status = $status; Seconds = $seconds; Detail = $detail })
        Write-ResultLine -Status $status -Text "$($band.compileTarget) / $loaderName in $seconds s - $detail"
    }
}

Write-Host ''
$results | Select-Object Minecraft, Loader, Status, Seconds, Detail | Format-Table -AutoSize | Out-String -Width 200 | Write-Host
if ($results.Count -eq 0) { throw 'The version matrix gave no version and loader to check.' }
$failures = @($results | Where-Object Status -eq 'FAIL')
if ($failures.Count -gt 0) { throw "$($failures.Count) of $($results.Count) singleplayer screen checks failed." }
Write-Host "All $($results.Count) singleplayer screen checks passed." -ForegroundColor Green
