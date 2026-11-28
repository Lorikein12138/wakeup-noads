# Shared signing credential and process helpers. Dot-sourcing only defines functions.
function New-ReleaseConsoleInputAdapter {
    return @{
        isInputRedirected = { [Console]::IsInputRedirected }
        getControlCAsInput = { [Console]::TreatControlCAsInput }
        setControlCAsInput = { param($Value) [Console]::TreatControlCAsInput = [bool]$Value }
        keyAvailable = { [Console]::KeyAvailable }
        readKey = { [Console]::ReadKey($true) }
        writePrompt = { param($Text) [Console]::Write($Text) }
        writeStatus = { param($Text) [Console]::WriteLine($Text) }
    }
}

function Clear-ReleaseQueuedKeys([hashtable]$InputAdapter) {
    while (& $InputAdapter.keyAvailable) { $null = & $InputAdapter.readKey }
}

function Read-ReleasePasswordCore {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][hashtable]$InputAdapter,
        [ValidateRange(0, 1024)][int]$MinimumLength = 0,
        [string]$Prompt = 'Keystore password: '
    )

    $secure = [Security.SecureString]::new()
    $controlCWasInput = $false
    $controlCChanged = $false
    $accepted = $false
    try {
        if (& $InputAdapter.isInputRedirected) { throw 'Secure password input requires an interactive PowerShell console.' }
        $controlCWasInput = [bool](& $InputAdapter.getControlCAsInput)
        if (-not $controlCWasInput) {
            $controlCChanged = $true
            & $InputAdapter.setControlCAsInput $true
        }
        Clear-ReleaseQueuedKeys $InputAdapter
        & $InputAdapter.writePrompt $Prompt
        while ($true) {
            $key = & $InputAdapter.readKey
            if ($null -eq $key) { throw 'Secure password input ended before submission.' }
            $keyName = [string]$key.Key
            $keyChar = [char]$key.KeyChar
            $control = ($key.Modifiers -band [ConsoleModifiers]::Control) -ne 0
            if ($keyName -eq 'Escape' -or ($control -and $keyName -in @('C', 'Z', 'D'))) { throw 'Secure password input was cancelled.' }
            if ($keyName -eq 'Backspace') {
                if ($secure.Length -gt 0) { $secure.RemoveAt($secure.Length - 1) }
                continue
            }
            if ($keyName -eq 'Enter') {
                if ($secure.Length -eq 0) { continue }
                if ($secure.Length -lt $MinimumLength) {
                    & $InputAdapter.writeStatus "Password must contain at least $MinimumLength characters."
                    continue
                }
                Clear-ReleaseQueuedKeys $InputAdapter
                $secure.MakeReadOnly()
                $accepted = $true
                return $secure
            }
            if ($control -or [char]::IsControl($keyChar)) { continue }
            $secure.AppendChar($keyChar)
        }
    } catch {
        if ($_.Exception.Message -like 'Secure password input*') { throw }
        throw 'Secure password input failed. Re-run from an interactive PowerShell 7 console.'
    } finally {
        if ($controlCChanged) {
            try { & $InputAdapter.setControlCAsInput $controlCWasInput }
            catch { $secure.Dispose(); throw 'Secure password console state could not be restored.' }
        }
        if (-not $accepted) { $secure.Dispose() }
        $key = $null
        $keyChar = [char]0
    }
}

function Read-ReleasePassword {
    [CmdletBinding()]
    param([ValidateRange(0, 1024)][int]$MinimumLength = 0)
    $prompt = if ($MinimumLength -gt 0) { 'New release keystore password: ' } else { 'Release keystore password: ' }
    return Read-ReleasePasswordCore -InputAdapter (New-ReleaseConsoleInputAdapter) -MinimumLength $MinimumLength -Prompt $prompt
}

function Invoke-ReleasePasswordProcess([string]$Executable, [string[]]$Arguments, [Security.SecureString]$Password, [switch]$ReadCertificate) {
    if (-not [IO.Path]::IsPathFullyQualified($Executable) -or -not $Password -or $Password.Length -eq 0) {
        throw 'Signing tool requires an absolute executable path and a validated credential'
    }
    $start = [Diagnostics.ProcessStartInfo]::new($Executable)
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    foreach ($argument in $Arguments) { $start.ArgumentList.Add($argument) }
    $variable = 'SLIM_V1_KEYSTORE_PASSWORD'
    $pointer = [IntPtr]::Zero
    $process = $null
    try {
        try {
            $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($Password)
            $start.Environment[$variable] = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
            $process = [Diagnostics.Process]::Start($start)
        } finally {
            $null = $start.Environment.Remove($variable)
            if ($pointer -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
        }
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        $null = $stderr.GetAwaiter().GetResult()
        $output = $stdout.GetAwaiter().GetResult()
        $certificateSha256 = $null
        if ($ReadCertificate -and $process.ExitCode -eq 0) {
            $fingerprint = [regex]::Match($output, '(?m)^\s*SHA256:\s*((?:[0-9A-Fa-f]{2}:){31}[0-9A-Fa-f]{2})\s*$')
            if ($fingerprint.Success) { $certificateSha256 = $fingerprint.Groups[1].Value.Replace(':', '').ToUpperInvariant() }
        }
        return @{ exitCode = $process.ExitCode; certificateSha256 = $certificateSha256 }
    } catch {
        throw 'Could not run the release signing tool'
    } finally {
        if ($process) { $process.Dispose() }
    }
}

function Get-LocalReleasePasswordPath([string]$ProjectRoot) {
    if (-not $IsWindows) { throw 'Saved release passwords require Windows DPAPI' }
    $local = [Environment]::GetFolderPath([Environment+SpecialFolder]::LocalApplicationData)
    if (-not [IO.Path]::IsPathFullyQualified($local) -or $local -notmatch '^[A-Za-z]:[\\/]') {
        throw 'A local Windows profile directory is required'
    }
    $local = [IO.Path]::GetFullPath($local)
    $directory = Join-Path $local 'wakeup-noads'
    $project = [IO.Path]::GetFullPath($ProjectRoot).TrimEnd([IO.Path]::DirectorySeparatorChar)
    if ($directory -eq $project -or $directory.StartsWith($project + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Saved release passwords must be outside the project worktree'
    }
    $drive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($local))
    if ($drive.DriveType -ne [IO.DriveType]::Fixed) { throw 'Saved release passwords require a local fixed drive' }
    $ancestor = [IO.DirectoryInfo]::new($local)
    while ($ancestor) {
        $null = Get-ReleaseCredentialItem $ancestor.FullName -Directory -Required
        $ancestor = $ancestor.Parent
    }
    return Join-Path $directory 'release-password.dpapi'
}

function Get-ReleaseCredentialItem([string]$Path, [switch]$Directory, [switch]$Required) {
    try {
        $item = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
    } catch [System.Management.Automation.ItemNotFoundException] {
        if ($Required) { throw 'Saved release password or its directory is missing' }
        return
    }
    if (($item.Attributes -band ([IO.FileAttributes]::ReparsePoint -bor [IO.FileAttributes]::Device)) -ne 0 -or
        $item.PSIsContainer -ne $Directory.IsPresent -or (-not $Directory -and $item.LinkType)) {
        throw 'Saved release password path must use ordinary files and directories without links'
    }
    return $item
}

function New-ReleaseCredentialAcl([Security.Principal.SecurityIdentifier]$Owner, [switch]$Directory) {
    $acl = if ($Directory) { [Security.AccessControl.DirectorySecurity]::new() } else { [Security.AccessControl.FileSecurity]::new() }
    $acl.SetOwner($Owner)
    $acl.SetAccessRuleProtection($true, $false)
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($Owner, 'FullControl', 'Allow'))
    return $acl
}

function Assert-ReleaseCredentialAcl($Item, [Security.Principal.SecurityIdentifier]$Owner) {
    $acl = [IO.FileSystemAclExtensions]::GetAccessControl($Item)
    $rules = $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])
    if ($acl.GetOwner([Security.Principal.SecurityIdentifier]) -ne $Owner -or -not $acl.AreAccessRulesProtected -or
        $rules.Count -ne 1 -or $rules[0].IdentityReference -ne $Owner -or $rules[0].IsInherited -or
        $rules[0].AccessControlType -ne 'Allow' -or $rules[0].FileSystemRights -ne 'FullControl') {
        throw 'Saved release password ACL must grant access only to the current Windows user'
    }
}

function Read-ReleaseCredentialFile([string]$Path, [Security.Principal.SecurityIdentifier]$Owner) {
    $item = Get-ReleaseCredentialItem $Path -Required
    Assert-ReleaseCredentialAcl $item $Owner
    if ($item.Length -eq 0 -or $item.Length -gt 32768) { throw 'Saved release password is empty or invalid' }
    try {
        $ciphertext = [IO.File]::ReadAllText($Path)
        if ($ciphertext -notmatch '\A(?:[a-fA-F0-9]{2})+\z') { throw 'Invalid DPAPI payload' }
        $credential = ConvertTo-SecureString -String $ciphertext -ErrorAction Stop
    } catch {
        throw 'Saved release password could not be decrypted by the current Windows user'
    }
    if ($credential.Length -eq 0) {
        $credential.Dispose()
        throw 'Saved release password is empty or invalid'
    }
    $credential.MakeReadOnly()
    return $credential
}

function Read-SavedReleasePassword([string]$Path) {
    $owner = [Security.Principal.WindowsIdentity]::GetCurrent().User
    $directory = Get-ReleaseCredentialItem (Split-Path -Parent $Path) -Directory -Required
    Assert-ReleaseCredentialAcl $directory $owner
    return Read-ReleaseCredentialFile $Path $owner
}

function Test-ReleasePasswordDestination([string]$Path, [Security.Principal.SecurityIdentifier]$Owner, [switch]$Replace) {
    $directory = Get-ReleaseCredentialItem (Split-Path -Parent $Path) -Directory
    if (-not $directory) { return $false }
    Assert-ReleaseCredentialAcl $directory $Owner
    $file = Get-ReleaseCredentialItem $Path
    if (-not $file) { return $false }
    Assert-ReleaseCredentialAcl $file $Owner
    if (-not $Replace) { throw 'A saved release password already exists. Use -ReplaceSavedPassword to replace it explicitly.' }
    return $true
}

function Write-SavedReleasePassword([string]$Path, [Security.SecureString]$Password, [switch]$Replace) {
    $owner = [Security.Principal.WindowsIdentity]::GetCurrent().User
    $directoryPath = Split-Path -Parent $Path
    if (-not (Get-ReleaseCredentialItem $directoryPath -Directory)) {
        $null = [IO.FileSystemAclExtensions]::Create([IO.DirectoryInfo]::new($directoryPath), (New-ReleaseCredentialAcl $owner -Directory))
    }
    $existing = Test-ReleasePasswordDestination $Path $owner -Replace:$Replace
    $temporary = Join-Path $directoryPath ('.release-password.' + [guid]::NewGuid().ToString('N') + '.tmp')
    $created = $false
    try {
        $ciphertext = ConvertFrom-SecureString -SecureString $Password -ErrorAction Stop
        $stream = [IO.FileSystemAclExtensions]::Create([IO.FileInfo]::new($temporary), [IO.FileMode]::CreateNew,
            [Security.AccessControl.FileSystemRights]::FullControl, [IO.FileShare]::None, 4096, [IO.FileOptions]::None,
            (New-ReleaseCredentialAcl $owner))
        $created = $true
        try {
            $bytes = [Text.Encoding]::ASCII.GetBytes($ciphertext)
            $stream.Write($bytes, 0, $bytes.Length)
            $stream.Flush($true)
        } finally { $stream.Dispose() }
        $roundtrip = Read-ReleaseCredentialFile $temporary $owner
        $roundtrip.Dispose()
        if ($existing) {
            $null = Test-ReleasePasswordDestination $Path $owner -Replace
            # Both paths are in the same private directory. Rename the validated file
            # with its protected ACL and avoid ReplaceFileW's separate metadata merge.
            [IO.File]::Move($temporary, $Path, $true)
        } else {
            [IO.File]::Move($temporary, $Path)
        }
    } finally {
        if ($created) { [IO.File]::Delete($temporary) }
    }
}
