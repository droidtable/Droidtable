param(
    [string]$HostRoot = 'D:\privat\Programming\darkdroid-build',
    # Build tree containing darkdroid-host\ (default: desktop build)
    [string]$BuildDirectory,
    # Plugin root (lib\darktable layout) the adapter loads (default: desktop install)
    [string]$ModuleDirectory,
    # Directory holding the libdarktable.dll the adapter must load (default: desktop install\bin)
    [string]$RuntimeBinDirectory
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$python = Join-Path $HostRoot 'msys64\ucrt64\bin\python.exe'
$editParamHelper = Join-Path $PSScriptRoot 'prepare_host_edit_params.py'
$semanticComparator = Join-Path $PSScriptRoot 'compare_xmp_semantics.py'
$target = Get-Content (Join-Path $root 'compatibility\darktable-target.json') -Raw | ConvertFrom-Json
$inventory = Get-Content (Join-Path $root 'compatibility\fixtures.json') -Raw | ConvertFrom-Json
$fixture = @($inventory.cases | Where-Object id -eq 'canon-cr2-sample1')
if ($fixture.Count -ne 1) { throw 'Expected one Canon fixture' }
$local = Join-Path $root 'compatibility\local'
$raw = Join-Path $local $fixture[0].rawPath
$xmp = Join-Path $local $fixture[0].xmpPath
function Get-Sha256([string]$Path) {
    (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}
if ((Get-Sha256 $raw) -ne $fixture[0].rawSha256 -or
    (Get-Sha256 $xmp) -ne $fixture[0].xmpSha256) { throw 'Fixture hashes do not match' }
function Get-TreeSnapshot([string[]]$Roots) {
    $entries = @{}
    foreach ($treeRoot in $Roots) {
        if (-not (Test-Path -LiteralPath $treeRoot)) { $entries["$treeRoot|absent"] = 'absent'; continue }
        foreach ($item in Get-ChildItem -LiteralPath $treeRoot -Recurse -Force -File -ErrorAction SilentlyContinue) {
            $hash = try { Get-Sha256 $item.FullName } catch { 'unreadable' }
            $entries[$item.FullName] = "$($item.Length)|$($item.LastWriteTimeUtc.Ticks)|$hash"
        }
    }
    $entries
}
function Compare-TreeSnapshot($Before, $After) {
    $changes = @()
    foreach ($key in $Before.Keys) {
        if (-not $After.ContainsKey($key)) { $changes += "removed: $key" }
        elseif ($After[$key] -ne $Before[$key]) { $changes += "modified: $key" }
    }
    foreach ($key in $After.Keys) { if (-not $Before.ContainsKey($key)) { $changes += "added: $key" } }
    $changes
}
# Real darktable state of the desktop user; the isolated host must never touch it.
$protectedRoots = @(
    (Join-Path $local 'inputs'),
    (Join-Path $env:LOCALAPPDATA 'darktable'),
    (Join-Path $env:APPDATA 'darktable'),
    (Join-Path $HOME '.config\darktable')
)
# Self-test: the guard must notice a rewritten file and a new sibling file.
$guardProbe = Join-Path ([IO.Path]::GetTempPath()) ('dd-guard-' + [Guid]::NewGuid().ToString('N'))
[void](New-Item -ItemType Directory -Path $guardProbe)
try {
    Set-Content -LiteralPath (Join-Path $guardProbe 'a.xmp') -Value 'one'
    $guardBefore = Get-TreeSnapshot @($guardProbe)
    if ((Compare-TreeSnapshot $guardBefore (Get-TreeSnapshot @($guardProbe))).Count -ne 0) { throw 'Guard self-test: false positive' }
    Set-Content -LiteralPath (Join-Path $guardProbe 'a.xmp') -Value 'two'
    Set-Content -LiteralPath (Join-Path $guardProbe 'b.xmp') -Value 'new'
    if ((Compare-TreeSnapshot $guardBefore (Get-TreeSnapshot @($guardProbe))).Count -ne 2) { throw 'Guard self-test: change not detected' }
} finally { Remove-Item -LiteralPath $guardProbe -Recurse -Force }
$protectedBefore = Get-TreeSnapshot $protectedRoots
if (-not $BuildDirectory) { $BuildDirectory = Join-Path $HostRoot 'build' }
if (-not $ModuleDirectory) { $ModuleDirectory = Join-Path $HostRoot 'install\lib\darktable' }
if (-not $RuntimeBinDirectory) { $RuntimeBinDirectory = Join-Path $HostRoot 'install\bin' }
$exe = Join-Path $BuildDirectory 'darkdroid-host\darkdroid_host_smoke.exe'
if (-not (Test-Path -LiteralPath $exe)) { throw 'Build the host adapter first' }
$run = Join-Path $local ('host-adapter\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ') + '-' + [Guid]::NewGuid().ToString('N'))
[void](New-Item -ItemType Directory -Path $run)
$resources = Join-Path $HostRoot 'install\share\darktable'
$modules = $ModuleDirectory
$oldPath = $env:PATH
$originalOmpThreads = $env:OMP_NUM_THREADS
$cases = @()
$workerCases = @()

function Invoke-HostCase(
    [string]$Name, [string]$Sidecar, [int]$Dimension, [int]$Cycles, [int]$Expected,
    [int]$ExpectedInit = 0, [int]$ExpectedRender = 0, [string]$RenderTest = 'none',
    [string]$RawOverride = $null, [string]$ResourceOverride = $null,
    [int]$ExpectedProcessExit = 0, [string]$EditOperation = $null,
    [int]$EditPriority = 0, [string]$EditParamsFile = $null
) {
    $work = Join-Path $run $Name
    [void](New-Item -ItemType Directory -Path $work)
    $caseResources = if ($ResourceOverride) { $ResourceOverride } else { $resources }
    $caseRaw = if ($RawOverride) { $RawOverride } else { $raw }
    $arguments = @(
        $caseResources, $modules, $work, $caseRaw, $Sidecar, "$Dimension", "$Cycles",
        "$Expected", "$ExpectedInit", "$ExpectedRender", $RenderTest
    )
    if ($EditOperation) {
        if (-not $EditParamsFile) { throw 'Edit probe requires a native parameter file' }
        $arguments += @($EditOperation, $EditParamsFile, "$EditPriority")
    }
    $info = New-Object Diagnostics.ProcessStartInfo
    $info.FileName = $exe
    $info.Arguments = (@(foreach ($argument in $arguments) {
        '"' + (($argument -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"'
    })) -join ' '
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $info.WorkingDirectory = $work
    $process = New-Object Diagnostics.Process
    $process.StartInfo = $info
    $exitCode = $null
    try {
        [void]$process.Start()
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(300000)) {
            Stop-Process -Id $process.Id -Force
            $process.WaitForExit()
            throw "Host case $Name timed out"
        }
        $exitCode = $process.ExitCode
        $stdout.Result | Set-Content (Join-Path $work 'stdout.txt') -Encoding UTF8
        $stderr.Result | Set-Content (Join-Path $work 'stderr.txt') -Encoding UTF8
        [ordered]@{ arguments = $arguments; exitCode = $exitCode; peakWorkingSetBytes = $process.PeakWorkingSet64 } |
            ConvertTo-Json | Set-Content (Join-Path $work 'command.json') -Encoding UTF8
        if ($exitCode -ne $ExpectedProcessExit) {
            throw "Host case $Name exited $exitCode; expected $ExpectedProcessExit; see $work"
        }
        if ($Expected -ne 0 -or $ExpectedInit -ne 0 -or $ExpectedRender -ne 0 -or $ExpectedProcessExit -ne 0) {
            $generatedOutput = @(Get-ChildItem -LiteralPath $work -File -Recurse |
                Where-Object { $_.Name -like '*.png*' })
            if ($generatedOutput.Count) {
                throw "Rejected case $Name left output artifacts: $($generatedOutput.Name -join ', ')"
            }
        } else {
            $published = @(Get-ChildItem -LiteralPath $work -File -Recurse |
                Where-Object { $_.Name -match '^render-\d+\.png$' })
            $staged = @(Get-ChildItem -LiteralPath $work -File -Recurse |
                Where-Object { $_.Name -like '*.png*' -and $_.Name -notmatch '^render-\d+\.png$' })
            $expectedPngs = if ($RenderTest -eq 'lossy-sidecar') { 0 } else { $Cycles }
            if ($published.Count -ne $expectedPngs -or $staged.Count) {
                throw "Successful case $Name did not publish exactly $Cycles PNGs cleanly"
            }
            $stdoutText = Get-Content -Raw -LiteralPath (Join-Path $work 'stdout.txt')
            $writeStatuses = [regex]::Matches($stdoutText, 'sidecar-write status=(\d+)')
            if ($writeStatuses.Count -ne $Cycles) {
                throw "Expected $Cycles sidecar preflight results for $Name"
            }
            if ($EditOperation) {
                $initializeStatuses = [regex]::Matches($stdoutText, 'edit-initialize status=0 unchanged-history=1')
                if ($initializeStatuses.Count -ne $Cycles) { throw "Hidden state changed on edit initialization: $Name" }
                $editStatuses = [regex]::Matches($stdoutText, 'edit status=(\d+)')
                if ($editStatuses.Count -ne $Cycles) {
                    throw "Expected $Cycles native edit results for $Name"
                }
                foreach ($editStatus in $editStatuses) {
                    if ([int]$editStatus.Groups[1].Value -ne 0) {
                        throw "Native $EditOperation edit did not append history in $Name"
                    }
                }
            }
            foreach ($cycle in 1..$Cycles) {
                $statusCode = [int]$writeStatuses[$cycle - 1].Groups[1].Value
                if ($RenderTest -eq 'lossy-sidecar') {
                    if ($statusCode -ne 9) { throw 'Lossy metadata serialization was not rejected' }
                    continue
                }
                if ($statusCode -ne 0) {
                    throw "Expected a validated native sidecar for $Name cycle $cycle, got $statusCode"
                }
                $writtenSidecar = Join-Path $work "sidecar-$cycle.xmp"
                if ($EditOperation) {
                    $initializedSidecar = Join-Path $work "initialized-$cycle.xmp"
                    $initializeReport = & $python -B $semanticComparator $Sidecar $initializedSidecar --json
                    $initializeExit = $LASTEXITCODE
                    $initializeReport | Set-Content (Join-Path $work "initialized-$cycle-comparison.json") -Encoding UTF8
                    if ($initializeExit -ne 0) { throw "Edit initialization changed semantic state: $Name" }
                }
                $compareArgs = @('-B', $semanticComparator, $Sidecar, $writtenSidecar, '--json')
                if ($EditOperation) {
                    $compareArgs += @('--edit-operation', $EditOperation, '--edit-params',
                                     $EditParamsFile, '--instance-priority', "$EditPriority")
                }
                $json = & $python @compareArgs
                $comparisonExit = $LASTEXITCODE
                $reportText = $json -join [Environment]::NewLine
                $reportText | Set-Content (Join-Path $work "sidecar-$cycle-comparison.json") -Encoding UTF8
                if ($comparisonExit -ne 0) { throw "Sidecar preservation failed: $Name cycle $cycle" }
            }
            $writtenSidecars = @(Get-ChildItem -LiteralPath $work -File -Filter 'sidecar-*.xmp')
            $expectedSidecars = if ($RenderTest -eq 'lossy-sidecar') { 0 } else { $Cycles }
            if ($writtenSidecars.Count -ne $expectedSidecars) {
                throw "Expected exactly $Cycles validated sidecars for $Name"
            }
        }
    } finally { $process.Dispose() }
    [ordered]@{
        name = $Name; expectedOpenStatus = $Expected; expectedInitStatus = $ExpectedInit
        expectedRenderStatus = $ExpectedRender; renderTest = $RenderTest
        expectedProcessExit = $ExpectedProcessExit; processExit = $exitCode
        cycles = $Cycles; directory = $work
    }
}

function Invoke-SupervisedWorkerCase(
    [string]$Name, [string]$Sidecar, [int]$TimeoutSeconds = 300,
    [string]$ResourceOverride = $null
) {
    $parameters = @{
        HostRoot = $HostRoot
        BuildDirectory = $BuildDirectory
        ModuleDirectory = $ModuleDirectory
        RuntimeBinDirectory = $RuntimeBinDirectory
        RunDirectory = Join-Path $run ('worker-' + $Name)
        RawPath = $raw
        SidecarPath = $Sidecar
        MaxDimension = 2048
        TimeoutSeconds = $TimeoutSeconds
    }
    if ($ResourceOverride) { $parameters.ResourceDirectory = $ResourceOverride }
    $result = & (Join-Path $PSScriptRoot 'Invoke-HostWorker.ps1') @parameters
    foreach ($log in @($result.stdoutPath, $result.stderrPath)) {
        if (-not (Test-Path -LiteralPath $log -PathType Leaf)) {
            throw "Worker $Name did not retain both native log streams"
        }
    }
    $result
}

try {
    $env:PATH = "$RuntimeBinDirectory;$(Join-Path $HostRoot 'msys64\ucrt64\bin');$oldPath"
    $cases += Invoke-HostCase 'preview cycles' $xmp 2048 2 0
    $cases += Invoke-HostCase 'full cycles' $xmp 0 2 0
    [xml]$lossyDocument = Get-Content -Raw -Encoding UTF8 -LiteralPath $xmp
    $lossyNs = New-Object Xml.XmlNamespaceManager($lossyDocument.NameTable)
    $lossyNs.AddNamespace('dc', 'http://purl.org/dc/elements/1.1/')
    $lossyNs.AddNamespace('rdf', 'http://www.w3.org/1999/02/22-rdf-syntax-ns#')
    $alternative = $lossyDocument.SelectSingleNode('//dc:rights/rdf:Alt', $lossyNs)
    $extraLanguage = $lossyDocument.CreateElement('rdf', 'li', 'http://www.w3.org/1999/02/22-rdf-syntax-ns#')
    $languageAttribute = $lossyDocument.CreateAttribute('xml', 'lang', 'http://www.w3.org/XML/1998/namespace')
    $languageAttribute.Value = 'fr'
    [void]$extraLanguage.Attributes.Append($languageAttribute)
    $extraLanguage.InnerText = 'Synthetic rights translation for rejection test'
    [void]$alternative.AppendChild($extraLanguage)
    $lossyXmp = Join-Path $run 'multilingual-rights.xmp'
    $lossyDocument.Save($lossyXmp)
    $cases += Invoke-HostCase 'reject-lossy-language-alternative' $lossyXmp 1 1 0 -RenderTest 'lossy-sidecar'
    $cases += Invoke-HostCase 'missing core resources' $xmp 2048 1 0 `
        -ExpectedInit 12 -ResourceOverride (Join-Path $run 'missing-resource-root')
    $cases += Invoke-HostCase 'missing output directory' $xmp 2048 1 0 `
        -ExpectedRender 15 -RenderTest 'missing-parent'
    $truncatedRaw = Join-Path $run 'truncated.cr2'
    $rawPrefix = [IO.File]::ReadAllBytes($raw)
    [IO.File]::WriteAllBytes($truncatedRaw, $rawPrefix[0..1023])
    $cases += Invoke-HostCase 'truncated RAW decoder failure' $xmp 2048 1 0 `
        -ExpectedRender 3 -RenderTest 'decoder' -RawOverride $truncatedRaw
    $malformedResources = Join-Path $run 'malformed-resources'
    [void](New-Item -ItemType Directory -Path $malformedResources)
    Copy-Item -Path (Join-Path $resources '*') -Destination $malformedResources -Recurse
    '{"version":1}' | Set-Content -LiteralPath (Join-Path $malformedResources 'wb_presets.json') -Encoding UTF8
    $cases += Invoke-HostCase 'worker exits on malformed WB resource' $xmp 2048 1 0 `
        -ResourceOverride $malformedResources -ExpectedProcessExit 1
    $fatalWorker = Invoke-SupervisedWorkerCase 'fatal-resource-exit' $xmp 300 $malformedResources
    if ($fatalWorker.outcome -ne 'worker-exit' -or $fatalWorker.workerExitCode -ne 1 -or
        (Test-Path -LiteralPath $fatalWorker.responsePath)) {
        throw 'Fatal native exit was not distinguished from a structured render error'
    }
    $workerCases += [ordered]@{ name = 'fatal-resource-exit'; outcome = $fatalWorker.outcome
        workerExitCode = $fatalWorker.workerExitCode; runDirectory = Split-Path -Parent $fatalWorker.requestPath }
    $restartAfterFatal = Invoke-SupervisedWorkerCase 'restart-after-fatal-exit' $xmp
    if ($restartAfterFatal.outcome -ne 'success' -or -not (Test-Path -LiteralPath $restartAfterFatal.outputPath)) {
        throw 'A fresh worker failed after a fatal native exit'
    }
    $workerCases += [ordered]@{ name = 'restart-after-fatal-exit'; outcome = $restartAfterFatal.outcome
        workerExitCode = $restartAfterFatal.workerExitCode; runDirectory = Split-Path -Parent $restartAfterFatal.requestPath }
    $cases += Invoke-HostCase 'worker restart after malformed resource 1' $xmp 2048 1 0
    $cases += Invoke-HostCase 'worker restart after malformed resource 2' $xmp 2048 1 0
    [xml]$variantDocument = Get-Content -LiteralPath $xmp -Raw
    $variantNamespace = New-Object Xml.XmlNamespaceManager($variantDocument.NameTable)
    $variantNamespace.AddNamespace('dt', 'http://darktable.sf.net/')
    $variantNamespace.AddNamespace('rdf', 'http://www.w3.org/1999/02/22-rdf-syntax-ns#')
    $description = $variantDocument.SelectSingleNode('//rdf:Description[@dt:xmp_version]', $variantNamespace)
    [void]$description.SetAttribute('history_end', 'http://darktable.sf.net/', '10')
    foreach ($name in @('history_auto_hash', 'history_current_hash', 'history_basic_hash')) {
        $description.RemoveAttribute($name, 'http://darktable.sf.net/')
    }
    $variant = Join-Path $run 'history-end-10.xmp'
    $variantDocument.Save($variant)
    $variantHash = Get-Sha256 $variant
    $variantInventory = Join-Path $run 'variant-inventory.json'
    [ordered]@{ cases = @([ordered]@{
        id = 'canon-host-history-end-10'; status = 'available'; rawPath = $fixture[0].rawPath
        xmpPath = $variant.Substring($local.Length + 1); rawSha256 = $fixture[0].rawSha256
        xmpSha256 = $variantHash; companions = @()
    }) } | ConvertTo-Json -Depth 5 | Set-Content $variantInventory -Encoding UTF8
    $variantBaseline = & (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') `
        -DarktableCli (Join-Path $HostRoot 'install\bin\darktable-cli.exe') `
        -FixtureId 'canon-host-history-end-10' -InventoryPath $variantInventory -MaxDimension 2048
    $cases += Invoke-HostCase 'explicit sidecar cycles' $variant 2048 2 0
    $mutations = @(
        @{ name = 'unknown-module'; attribute = 'operation'; value = 'darkdroid_unknown_module'; status = 6 },
        @{ name = 'future-module'; attribute = 'modversion'; value = '9999'; status = 7 },
        @{ name = 'legacy-module'; attribute = 'modversion'; value = '1'; status = 7 },
        @{ name = 'future-blend'; attribute = 'blendop_version'; value = '9999'; status = 8 },
        @{ name = 'multiple-instance'; attribute = 'multi_priority'; value = '1'; status = 9 },
        @{ name = 'invalid-parameters'; attribute = 'params'; value = 'zz'; status = 5 },
        @{ name = 'invalid-sequence'; attribute = 'num'; value = '99'; status = 9 }
    )
    foreach ($mutation in $mutations) {
        [xml]$document = Get-Content -LiteralPath $xmp -Raw
        $namespace = New-Object Xml.XmlNamespaceManager($document.NameTable)
        $namespace.AddNamespace('dt', 'http://darktable.sf.net/')
        $namespace.AddNamespace('rdf', 'http://www.w3.org/1999/02/22-rdf-syntax-ns#')
        $item = $document.SelectSingleNode('//dt:history/rdf:Seq/rdf:li', $namespace)
        if (-not $item) { throw 'Missing history node for mutation' }
        [void]$item.SetAttribute($mutation.attribute, 'http://darktable.sf.net/', $mutation.value)
        $sidecar = Join-Path $run ($mutation.name + '.xmp')
        $document.Save($sidecar)
        if ($mutation.name -eq 'unknown-module') { $unsupportedWorkerSidecar = $sidecar }
        $cases += Invoke-HostCase $mutation.name $sidecar 2048 1 $mutation.status
    }
    $unsupportedWorker = Invoke-SupervisedWorkerCase 'unsupported-history' $unsupportedWorkerSidecar
    if ($unsupportedWorker.outcome -ne 'native-error' -or
        $unsupportedWorker.workerExitCode -ne 0 -or $unsupportedWorker.workerResult.status -ne 6 -or
        (Test-Path -LiteralPath $unsupportedWorker.outputPath)) {
        throw 'Unsupported history was not returned as a structured native rejection'
    }
    $workerCases += [ordered]@{ name = 'unsupported-history'; outcome = $unsupportedWorker.outcome
        status = $unsupportedWorker.workerResult.status; workerExitCode = $unsupportedWorker.workerExitCode
        runDirectory = Split-Path -Parent $unsupportedWorker.requestPath }
    $timeoutWorker = Invoke-SupervisedWorkerCase 'timeout-cancellation' $xmp 1
    $stagedAfterTimeout = @(Get-ChildItem -LiteralPath (Split-Path -Parent $timeoutWorker.requestPath) -File |
        Where-Object { $_.Name -match '^render\.png\.darkdroid-[A-Za-z0-9]{6}$' })
    if ($timeoutWorker.outcome -ne 'timeout' -or (Test-Path -LiteralPath $timeoutWorker.outputPath) -or
        $stagedAfterTimeout.Count -ne 0) {
        throw 'Timed-out worker was not terminated with staged output discarded'
    }
    $workerCases += [ordered]@{ name = 'timeout-cancellation'; outcome = $timeoutWorker.outcome
        workerExitCode = $timeoutWorker.workerExitCode; runDirectory = Split-Path -Parent $timeoutWorker.requestPath }
    $restartAfterTimeout = Invoke-SupervisedWorkerCase 'restart-after-timeout' $xmp
    if ($restartAfterTimeout.outcome -ne 'success' -or -not (Test-Path -LiteralPath $restartAfterTimeout.outputPath)) {
        throw 'A fresh worker failed after timeout cancellation'
    }
    $workerCases += [ordered]@{ name = 'restart-after-timeout'; outcome = $restartAfterTimeout.outcome
        workerExitCode = $restartAfterTimeout.workerExitCode; runDirectory = Split-Path -Parent $restartAfterTimeout.requestPath }
    $cases += Invoke-HostCase 'missing-sidecar' (Join-Path $run 'missing.xmp') 2048 1 3
    $malformed = Join-Path $run 'malformed.xmp'
    '<not-closed' | Set-Content -LiteralPath $malformed -Encoding UTF8
    $cases += Invoke-HostCase 'malformed-xml' $malformed 2048 1 5
    # Custom module order requires the sidecar's own order list.
    [xml]$orderDocument = Get-Content -LiteralPath $xmp -Raw
    $orderNamespace = New-Object Xml.XmlNamespaceManager($orderDocument.NameTable)
    $orderNamespace.AddNamespace('dt', 'http://darktable.sf.net/')
    $orderNamespace.AddNamespace('rdf', 'http://www.w3.org/1999/02/22-rdf-syntax-ns#')
    $orderDescription = $orderDocument.SelectSingleNode('//rdf:Description[@dt:xmp_version]', $orderNamespace)
    [void]$orderDescription.SetAttribute('iop_order_version', 'http://darktable.sf.net/', '0')
    $orderDescription.RemoveAttribute('iop_order_list', 'http://darktable.sf.net/')
    $customWithoutList = Join-Path $run 'custom-order-without-list.xmp'
    $orderDocument.Save($customWithoutList)
    $cases += Invoke-HostCase 'custom-order-without-list' $customWithoutList 2048 1 9

    # Drawn masks, retouch, multiple named instances and custom order (user-supplied fixtures).
    $maskFixtures = @(
        @{ id = 'canon-cr2-masks-7894'; singleThread = $true },
        # denoiseprofile output depends on the thread count; compare deterministically
        @{ id = 'canon-cr2-masks-8136'; singleThread = $true }
    )
    $maskResults = @()
    foreach ($maskFixture in $maskFixtures) {
        $case = @($inventory.cases | Where-Object id -eq $maskFixture.id)
        if ($case.Count -ne 1) { throw "Expected one fixture $($maskFixture.id)" }
        $maskRaw = Join-Path $local $case[0].rawPath
        $maskXmp = Join-Path $local $case[0].xmpPath
        if ((Get-Sha256 $maskRaw) -ne $case[0].rawSha256 -or (Get-Sha256 $maskXmp) -ne $case[0].xmpSha256) {
            throw "Fixture hashes do not match for $($maskFixture.id)"
        }
        $oldThreads = $env:OMP_NUM_THREADS
        try {
            if ($maskFixture.singleThread) { $env:OMP_NUM_THREADS = '1' }
            $maskBaseline = @(& (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') `
                -DarktableCli (Join-Path $HostRoot 'install\bin\darktable-cli.exe') `
                -FixtureId $maskFixture.id -MaxDimension 2048)[-1]
            $cases += Invoke-HostCase "$($maskFixture.id) cycles" $maskXmp 2048 2 0 -RawOverride $maskRaw
        } finally { $env:OMP_NUM_THREADS = $oldThreads }
        $maskResults += [ordered]@{ id = $maskFixture.id; baseline = $maskBaseline
            singleThread = $maskFixture.singleThread }
        if ($maskFixture.id -eq 'canon-cr2-masks-7894') {
            [xml]$maskDocument = Get-Content -LiteralPath $maskXmp -Raw
            $maskNamespace = New-Object Xml.XmlNamespaceManager($maskDocument.NameTable)
            $maskNamespace.AddNamespace('dt', 'http://darktable.sf.net/')
            $maskNamespace.AddNamespace('rdf', 'http://www.w3.org/1999/02/22-rdf-syntax-ns#')
            $maskItem = $maskDocument.SelectSingleNode('//dt:masks_history/rdf:Seq/rdf:li', $maskNamespace)
            $maskItem.RemoveAttribute('mask_id', 'http://darktable.sf.net/')
            $missingMaskId = Join-Path $run 'missing-mask-id.xmp'
            $maskDocument.Save($missingMaskId)
            $cases += Invoke-HostCase 'missing-mask-id' $missingMaskId 2048 1 5 -RawOverride $maskRaw
        }
    }
    if (-not (Test-Path -LiteralPath $python -PathType Leaf)) {
        throw 'The configured MSYS2 Python interpreter is missing'
    }
    $editProbeDirectory = Join-Path $run 'edit-parameter-probes'
    [void](New-Item -ItemType Directory -Path $editProbeDirectory)
    $exposureParams = Join-Path $editProbeDirectory 'exposure-params.bin'
    $exposureMetadata = (& $python $editParamHelper $xmp exposure $exposureParams |
        ConvertFrom-Json)
    if ($LASTEXITCODE -ne 0) { throw 'Could not prepare the exposure edit probe' }
    $oldEditThreads = $env:OMP_NUM_THREADS
    $env:OMP_NUM_THREADS = '1'
    $cases += Invoke-HostCase 'exposure-native-edit-append' $xmp 2048 1 0 `
        -RawOverride $raw -EditOperation $exposureMetadata.operation `
        -EditPriority $exposureMetadata.instancePriority -EditParamsFile $exposureParams

    $localContrastFixture = @($inventory.cases | Where-Object id -eq 'canon-cr2-masks-8136')
    if ($localContrastFixture.Count -ne 1) { throw 'Expected the local-contrast fixture' }
    $localContrastRaw = Join-Path $local $localContrastFixture[0].rawPath
    $localContrastXmp = Join-Path $local $localContrastFixture[0].xmpPath
    $localContrastParams = Join-Path $editProbeDirectory 'local-contrast-params.bin'
    $localContrastMetadata = (& $python $editParamHelper $localContrastXmp bilat $localContrastParams |
        ConvertFrom-Json)
    if ($LASTEXITCODE -ne 0) { throw 'Could not prepare the local-contrast edit probe' }
    $cases += Invoke-HostCase 'local-contrast-native-edit-append' $localContrastXmp 2048 1 0 `
        -RawOverride $localContrastRaw -EditOperation $localContrastMetadata.operation `
        -EditPriority $localContrastMetadata.instancePriority -EditParamsFile $localContrastParams

    $reloadCases = @(
        @{ name = 'preview cycles'; fixture = $fixture[0]; edited = $false; threads = $oldEditThreads },
        @{ name = 'exposure-native-edit-append'; fixture = $fixture[0]; edited = $true; threads = '1' },
        @{ name = 'local-contrast-native-edit-append'; fixture = $localContrastFixture[0]; edited = $true; threads = '1' }
    )
    foreach ($maskFixture in $maskFixtures) {
        $complexFixture = @($inventory.cases | Where-Object id -eq $maskFixture.id)[0]
        $reloadCases += @{
            name = "$($complexFixture.id) cycles"; fixture = $complexFixture; edited = $false; threads = '1'
        }
    }
    $maskedEditCases = @(
        @{ fixtureId = 'canon-cr2-masks-7894'; priority = 1; maskMode = 7 },
        @{ fixtureId = 'canon-cr2-masks-7894'; priority = 2; maskMode = 3 },
        @{ fixtureId = 'canon-cr2-masks-8136'; priority = 1; maskMode = 3 },
        @{ fixtureId = 'canon-cr2-masks-8136'; priority = 3; maskMode = 3 }
    )
    foreach ($maskedEdit in $maskedEditCases) {
        $complexFixture = @($inventory.cases | Where-Object id -eq $maskedEdit.fixtureId)[0]
        $complexRaw = Join-Path $local $complexFixture.rawPath
        $complexXmp = Join-Path $local $complexFixture.xmpPath
        $caseName = "$($complexFixture.id)-exposure-$($maskedEdit.priority)"
        $params = Join-Path $editProbeDirectory "$caseName.bin"
        $metadata = (& $python -B $editParamHelper $complexXmp exposure $params `
            --priority $maskedEdit.priority | ConvertFrom-Json)
        if ($LASTEXITCODE -ne 0) { throw "Cannot prepare masked-instance probe: $caseName" }
        if ($metadata.instancePriority -ne $maskedEdit.priority -or -not $metadata.instanceNamed -or
            $metadata.maskMode -ne $maskedEdit.maskMode) {
            throw "Fixture no longer exercises the intended named/masked instance: $caseName"
        }
        $cases += Invoke-HostCase $caseName $complexXmp 2048 1 0 `
            -RawOverride $complexRaw -EditOperation exposure `
            -EditPriority $maskedEdit.priority -EditParamsFile $params
        $reloadCases += @{ name = $caseName; fixture = $complexFixture; edited = $true; threads = '1' }
    }

    $editComparisons = @()
    foreach ($editCase in $reloadCases) {
        $env:OMP_NUM_THREADS = $editCase.threads
        $work = Join-Path $run $editCase.name
        $editedFixture = $editCase.fixture | ConvertTo-Json -Depth 10 | ConvertFrom-Json
        $savedSidecar = Join-Path $work 'sidecar-1.xmp'
        $editedFixture.xmpPath = $savedSidecar.Substring($local.Length + 1)
        $editedFixture.xmpSha256 = Get-Sha256 $savedSidecar
        $editedInventory = Join-Path $work 'edited-fixture.json'
        @{ cases = @($editedFixture) } | ConvertTo-Json -Depth 12 |
            Set-Content -LiteralPath $editedInventory -Encoding UTF8
        $reloaded = @(& (Join-Path $PSScriptRoot 'Render-DesktopReference.ps1') `
            -DarktableCli (Join-Path $HostRoot 'install\bin\darktable-cli.exe') `
            -InventoryPath $editedInventory -FixtureId $editedFixture.id -MaxDimension 2048)[-1]
        $metrics = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') `
            -First (Join-Path $work 'render-1.png') -Second (Join-Path $reloaded 'render-1\reference.png')
        if ($metrics.changedSamples -ne 0) { throw "Saved edit reload differs: $($editCase.name)" }
        $effect = $null
        if ($editCase.edited) {
            $originalWork = if ($editedFixture.id -eq 'canon-cr2-sample1') {
                Join-Path $run 'preview cycles'
            } else { Join-Path $run "$($editedFixture.id) cycles" }
            $effect = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') `
                -First (Join-Path $originalWork 'render-1.png') -Second (Join-Path $work 'render-1.png')
            if ($effect.changedSamples -eq 0) { throw "Edit had no visible pixel effect: $($editCase.name)" }
        }
        $editComparisons += @{ name = $editCase.name; edited = $editCase.edited
            desktopReload = $reloaded; metrics = $metrics; editEffect = $effect }
    }
    $env:OMP_NUM_THREADS = $oldEditThreads

    $previewBaseline = Get-Content (Join-Path $HostRoot 'evidence\preview-run-directory.txt')
    $fullBaseline = Get-Content (Join-Path $HostRoot 'evidence\full-run-directory.txt')
    $comparisons = @()
    $workerMetrics = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') `
        -First (Join-Path $previewBaseline 'render-1\reference.png') `
        -Second $restartAfterFatal.outputPath
    $comparisons += [ordered]@{ mode = 'supervised-worker-preview'; cycle = 1; metrics = $workerMetrics }
    if ($workerMetrics.changedSamples -ne 0 -or $workerMetrics.maxAbsoluteError16Bit -ne 0) {
        throw 'Supervised worker output differs from source-built CLI'
    }
    foreach ($mode in @('preview', 'full')) {
        $work = Join-Path $run "$mode cycles"
        $baseline = if ($mode -eq 'preview') { $previewBaseline } else { $fullBaseline }
        foreach ($cycle in 1..2) {
            $metrics = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') `
                -First (Join-Path $baseline 'render-1\reference.png') -Second (Join-Path $work "render-$cycle.png")
            $comparisons += [ordered]@{ mode = $mode; cycle = $cycle; metrics = $metrics }
            if ($metrics.changedSamples -ne 0 -or $metrics.maxAbsoluteError16Bit -ne 0) {
                $comparisons | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $run 'comparisons.json')
                throw "Adapter $mode cycle $cycle differs from source-built CLI"
            }
        }
    }
    foreach ($cycle in 1..2) {
        $metrics = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') `
            -First (Join-Path $variantBaseline 'render-1\reference.png') `
            -Second (Join-Path $run "explicit sidecar cycles\render-$cycle.png")
        $comparisons += [ordered]@{ mode = 'explicit-sidecar'; cycle = $cycle; metrics = $metrics }
        if ($metrics.changedSamples -ne 0) { throw 'Explicit sidecar was not rendered equivalently' }
    }
    $variantDifference = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') `
        -First (Join-Path $run 'preview cycles\render-1.png') `
        -Second (Join-Path $run 'explicit sidecar cycles\render-1.png')
    if ($variantDifference.changedSamples -eq 0) { throw 'Variant did not exercise a changed history' }
    foreach ($maskResult in $maskResults) {
        foreach ($cycle in 1..2) {
            $metrics = & (Join-Path $PSScriptRoot 'Compare-ReferencePixels.ps1') `
                -First (Join-Path $maskResult.baseline 'render-1\reference.png') `
                -Second (Join-Path $run "$($maskResult.id) cycles\render-$cycle.png")
            $comparisons += [ordered]@{ mode = $maskResult.id; cycle = $cycle; metrics = $metrics }
            if ($metrics.changedSamples -ne 0 -or $metrics.maxAbsoluteError16Bit -ne 0) {
                $comparisons | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $run 'comparisons.json')
                throw "Adapter $($maskResult.id) cycle $cycle differs from source-built CLI"
            }
        }
    }
    if ($comparisons.Count -ne 11) { throw 'Expected exactly eleven adapter/worker-to-CLI comparisons' }
    if ((Get-Sha256 $raw) -ne $fixture[0].rawSha256 -or
        (Get-Sha256 $xmp) -ne $fixture[0].xmpSha256 -or
        (Get-Sha256 $variant) -ne $variantHash) { throw 'Fixture inputs changed' }
    foreach ($complexFixture in @($inventory.cases | Where-Object status -eq 'available')) {
        if ((Get-Sha256 (Join-Path $local $complexFixture.rawPath)) -ne $complexFixture.rawSha256 -or
            (Get-Sha256 (Join-Path $local $complexFixture.xmpPath)) -ne $complexFixture.xmpSha256) {
            throw "Original fixture changed: $($complexFixture.id)"
        }
    }
    $isolationChanges = @(Compare-TreeSnapshot $protectedBefore (Get-TreeSnapshot $protectedRoots))
    if ($isolationChanges.Count -ne 0) {
        throw "Write isolation violated (close desktop darktable if it changed its own files): $($isolationChanges -join '; ')"
    }
    $libraryFiles = @(Get-ChildItem -LiteralPath $run -Recurse -Force -File |
        Where-Object { $_.Name -match '\.(db|db-wal|db-shm|db-journal|lock)$|^(library|data)\.db' })
    if ($libraryFiles.Count -ne 0) { throw "Persistent library files leaked: $($libraryFiles.FullName -join '; ')" }
    $leakedCandidates = @(Get-ChildItem -LiteralPath $run -Recurse -Force -File |
        Where-Object { $_.FullName -match '\\(tmp|cache)\\' })
    if ($leakedCandidates.Count -ne 0) { throw "Engine temporary files leaked: $($leakedCandidates.FullName -join '; ')" }
    [ordered]@{
        writeIsolation = [ordered]@{
            protectedRoots = $protectedRoots
            protectedFilesChecked = $protectedBefore.Count
            changes = 0
            libraryFilesInWorkDirs = 0
            leakedTemporaryFiles = 0
        }
        sourceCommit = $target.commit
        buildDirectory = $BuildDirectory
        moduleDirectory = $ModuleDirectory
        runtimeBinDirectory = $RuntimeBinDirectory
        adapterSha256 = Get-Sha256 (Join-Path $BuildDirectory 'darkdroid-host\libdarkdroid_host.dll')
        hostSha256 = Get-Sha256 $exe
        cases = $cases
        workerCases = $workerCases
        comparisons = $comparisons
        editComparisons = $editComparisons
        explicitSidecarBaseline = $variantBaseline
        maskFixtures = $maskResults
        explicitSidecarDifferenceFromOriginal = $variantDifference
        inputsUnchanged = $true
    } | ConvertTo-Json -Depth 10 | Set-Content (Join-Path $run 'result.json') -Encoding UTF8
} finally {
    $env:PATH = $oldPath
    $env:OMP_NUM_THREADS = $originalOmpThreads
}
Write-Host "Host adapter checks passed: $run"
return $run
