import { execFile, spawn } from 'node:child_process'
import { lstat, mkdtemp, realpath, rm, writeFile } from 'node:fs/promises'
import { basename, dirname, isAbsolute, join } from 'node:path'
import { promisify } from 'node:util'

const runFile = promisify(execFile)

// Both modes use the same script so the apply helper has already been parsed
// successfully before the running app is asked to quit.
const PORTABLE_UPDATE_SCRIPT = String.raw`
param(
  [switch]$Apply,
  [string]$Archive,
  [string]$InstallDir,
  [string]$RunningExe,
  [string]$BackupDir,
  [int]$ProcessId
)
$ErrorActionPreference = 'Stop'
$extractDir = Join-Path $PSScriptRoot 'extracted'
$newExe = Join-Path $InstallDir 'SingComfy.exe'

function Get-UpdateRoot {
  $root = $extractDir
  if (!(Test-Path -LiteralPath (Join-Path $root 'SingComfy.exe') -PathType Leaf)) {
    $entries = @(Get-ChildItem -LiteralPath $root -Force)
    if ($entries.Count -ne 1 -or !$entries[0].PSIsContainer) {
      throw 'The update archive has no SingComfy.exe at its root.'
    }
    $root = $entries[0].FullName
  }
  if (!(Test-Path -LiteralPath (Join-Path $root 'SingComfy.exe') -PathType Leaf) -or
      !(Test-Path -LiteralPath (Join-Path $root 'resources/app.asar') -PathType Leaf)) {
    throw 'The update archive is missing SingComfy.exe or resources/app.asar.'
  }
  return $root
}

function Get-Destination($root, $entry) {
  return (Join-Path $InstallDir $entry.FullName.Substring($root.Length + 1))
}

function Assert-Destinations($root) {
  # Check parents before children so an existing junction is never traversed.
  $entries = Get-ChildItem -LiteralPath $root -Force -Recurse | Sort-Object FullName
  foreach ($entry in $entries) {
    $destination = Get-Destination $root $entry
    try {
      $attributes = [IO.File]::GetAttributes($destination)
    } catch [IO.FileNotFoundException], [IO.DirectoryNotFoundException] {
      continue
    }
    $directory = [bool]($attributes -band [IO.FileAttributes]::Directory)
    if (($attributes -band [IO.FileAttributes]::ReparsePoint) -or
        ($directory -ne $entry.PSIsContainer) -or
        (!$directory -and ($attributes -band [IO.FileAttributes]::ReadOnly))) {
      throw "The update cannot replace $destination."
    }
  }
}

if (!$Apply) {
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $zip = [IO.Compression.ZipFile]::OpenRead($Archive)
  try {
    foreach ($entry in $zip.Entries) {
      $name = $entry.FullName.Replace('\', '/').TrimEnd('/')
      foreach ($segment in $name.Split('/')) {
        if (!$segment -or $segment.IndexOfAny([IO.Path]::GetInvalidFileNameChars()) -ge 0 -or
            $segment.EndsWith('.') -or $segment.EndsWith(' ') -or
            $segment -match '^(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(\s*\.|$)') {
          throw 'The update archive contains an unsafe file path.'
        }
      }
      if ((($entry.ExternalAttributes -shr 16) -band 0xf000) -eq 0xa000 -or
          ($entry.ExternalAttributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'The update archive contains a symbolic link or reparse point.'
      }
    }
  } finally {
    $zip.Dispose()
  }
  [IO.Compression.ZipFile]::ExtractToDirectory($Archive, $extractDir)
  Assert-Destinations (Get-UpdateRoot)
  exit 0
}

$changes = [Collections.Generic.List[object]]::new()
$newDirectories = [Collections.Generic.List[string]]::new()
$exited = $false
$keepBackup = $false
try {
  $runningApp = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
  if ($runningApp -and !$runningApp.WaitForExit(45000)) {
    throw 'SingComfy did not shut down before the update timed out.'
  }
  $exited = $true
  $root = Get-UpdateRoot
  Assert-Destinations $root
  $backupFiles = Join-Path $BackupDir 'files'
  $incoming = Join-Path $BackupDir 'incoming'
  $entries = Get-ChildItem -LiteralPath $root -Force -Recurse | Sort-Object FullName
  foreach ($entry in $entries) {
    $destination = Get-Destination $root $entry
    if ($entry.PSIsContainer) {
      if (![IO.Directory]::Exists($destination)) {
        [void][IO.Directory]::CreateDirectory($destination)
        $newDirectories.Add($destination)
      }
      continue
    }
    [IO.File]::Copy($entry.FullName, $incoming)
    $backup = $null
    if ([IO.File]::Exists($destination)) {
      $backup = Join-Path $backupFiles $entry.FullName.Substring($root.Length + 1)
      [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($backup))
      [IO.File]::Move($destination, $backup)
    }
    $change = @{ Destination = $destination; Backup = $backup; Installed = $false }
    $changes.Add($change)
    [IO.File]::Move($incoming, $destination)
    $change.Installed = $true
  }
  Start-Process -FilePath $newExe -WorkingDirectory $InstallDir
} catch {
  $failure = $_.Exception.Message
  for ($index = $changes.Count - 1; $index -ge 0; $index--) {
    $change = $changes[$index]
    try {
      if ($change.Installed) { [IO.File]::Delete($change.Destination) }
      if ($change.Backup) { [IO.File]::Move($change.Backup, $change.Destination) }
    } catch {
      $keepBackup = $true
      $failure += " Rollback failed for $($change.Destination): $($_.Exception.Message)"
    }
  }
  for ($index = $newDirectories.Count - 1; $index -ge 0; $index--) {
    try { [IO.Directory]::Delete($newDirectories[$index]) } catch {}
  }
  if ($keepBackup) { $failure += " Backup retained at $BackupDir." }
  if ($exited -and !$keepBackup) {
    try { Start-Process -FilePath $RunningExe -WorkingDirectory $InstallDir } catch {
      $failure += " Could not restart SingComfy: $($_.Exception.Message)"
    }
  }
  $log = Join-Path (Split-Path -Parent $PSScriptRoot) 'portable-update-error.log'
  Set-Content -LiteralPath $log -Value $failure -Encoding UTF8
} finally {
  if (!$keepBackup) { Remove-Item -LiteralPath $BackupDir -Recurse -Force -ErrorAction SilentlyContinue }
  Remove-Item -LiteralPath $PSScriptRoot -Recurse -Force -ErrorAction SilentlyContinue
}
`

export async function launchPortableUpdate(archive: string, updatesDir: string, canRestart: () => boolean): Promise<void> {
  const windows = process.env.SystemRoot
  if (!windows || !isAbsolute(windows)) throw new Error('Could not locate Windows PowerShell.')
  const powershell = join(windows, 'System32', 'WindowsPowerShell', 'v1.0', 'powershell.exe')
  const installDir = await realpath(dirname(process.execPath))
  const runningExe = join(installDir, basename(process.execPath))
  if (!(await lstat(runningExe)).isFile()) throw new Error('Could not verify the portable SingComfy executable.')

  // Creating the backup directory doubles as a write probe and keeps backups
  // and replacement files on the same filesystem as the executable.
  let backupDir: string
  try {
    backupDir = await mkdtemp(join(installDir, '.singcomfy-update-'))
  } catch {
    throw new Error('The portable installation folder is not writable.')
  }
  let staging: string | undefined
  try {
    staging = await mkdtemp(join(updatesDir, 'portable-'))
    const script = join(staging, 'update.ps1')
    // Windows PowerShell 5.1 needs a BOM to read UTF-8 script source.
    await writeFile(script, '\uFEFF' + PORTABLE_UPDATE_SCRIPT, { flag: 'wx' })
    const args = ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', script, '-InstallDir', installDir]
    try {
      await runFile(powershell, [...args, '-Archive', archive], { windowsHide: true, timeout: 180_000 })
    } catch (error) {
      const detail = (error as { stderr?: string }).stderr?.trim().split(/\r?\n/)[0]
      throw new Error(detail || 'Could not extract and verify the portable update archive.')
    }
    if (!canRestart()) throw new Error('SingComfy is already shutting down.')
    const child = spawn(powershell, [
      ...args, '-Apply', '-RunningExe', runningExe, '-BackupDir', backupDir, '-ProcessId', String(process.pid),
    ], { windowsHide: true, detached: true, stdio: 'ignore' })
    await new Promise<void>((resolve, reject) => {
      child.once('spawn', resolve)
      child.once('error', reject)
    })
    child.unref()
  } catch (error) {
    const dirs = staging ? [staging, backupDir] : [backupDir]
    const cleanup = await Promise.allSettled(dirs.map((dir) => rm(dir, { recursive: true, force: true })))
    for (const result of cleanup) {
      if (result.status === 'rejected') console.warn('Could not clean portable update staging files', result.reason)
    }
    throw error
  }
}
