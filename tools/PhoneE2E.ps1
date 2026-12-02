# SPDX-License-Identifier: GPL-3.0-or-later
# Shared helper for the tools/Test-Android*.ps1 device suites. Dot-source it from the script:
#   . (Join-Path $PSScriptRoot 'PhoneE2E.ps1')

# If [Log] contains an uncaught exception that killed a droidtable process (the polling loops add
# AndroidRuntime:E to their logcat dump, so the FATAL block lands in [Log]), returns its first
# exception line (e.g. "java.io.FileNotFoundException: open failed: EACCES ..."); otherwise $null.
# The loops break on a crash immediately instead of waiting out the whole -TimeoutMinutes.
function Test-AppCrash([string]$Log) {
    if ($Log -match '(?s)FATAL EXCEPTION.*?Process: droidtable\.app') {
        return @($Log -split "`n" | Where-Object { $_ -match 'FATAL EXCEPTION|Exception:|Error:' } | Select-Object -First 1)[0]
    }
    return $null
}
