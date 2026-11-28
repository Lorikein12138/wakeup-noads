import test, { after } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFile, mkdir, mkdtemp, rm, rmdir, writeFile } from 'node:fs/promises';
import path from 'node:path';

const cache = path.resolve('tools/_cache/slim-v1-signing-password-tests');
const input = path.resolve('scripts/signing-input.ps1');
after(() => rmdir(cache).catch(() => {}));

const common = String.raw`
param([string]$FixtureRoot, [string]$InputScript, [string]$Node)
$ErrorActionPreference = 'Stop'
. $InputScript
$directory = Join-Path $FixtureRoot 'credentials'
$target = Join-Path $directory 'release-password.dpapi'
$plain = [guid]::NewGuid().ToString('N') + ' F"!'
$other = [guid]::NewGuid().ToString('N')
$secret = ConvertTo-SecureString -String $plain -AsPlainText -Force
$replacement = ConvertTo-SecureString -String $other -AsPlainText -Force
function Assert-Rejected([scriptblock]$Run, [string]$Expected) {
    $rejected = $false
    try { $null = & $Run }
    catch {
        if ($_.Exception.Message -notmatch $Expected) { throw }
        $rejected = $true
    }
    if (-not $rejected) { throw "Operation should have failed with $Expected" }
}
function Assert-Secret([string]$Expected) {
    $restored = Read-SavedReleasePassword $target
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($restored)
    try {
        if ([Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer) -cne $Expected) { throw 'Credential did not round-trip' }
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
        $restored.Dispose()
    }
}
`;

async function exercise(t, body, prepare = async () => {}) {
  await mkdir(cache, { recursive: true });
  const root = await mkdtemp(path.join(cache, 'run-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  await prepare(root);
  const runner = path.join(root, 'run.ps1');
  await writeFile(runner, common + '\ntry {\n' + body + '\n} finally { $secret.Dispose(); $replacement.Dispose() }\n"fixture passed"\n');
  const env = { ...process.env };
  delete env.SLIM_V1_KEYSTORE_PASSWORD;
  const result = spawnSync('pwsh.exe', ['-NoProfile', '-NonInteractive', '-File', runner, root, input, process.execPath],
    { env, encoding: 'utf8', timeout: 30000 });
  assert.ifError(result.error);
  assert.equal(result.status, 0, result.stderr || result.stdout);
  assert.equal(result.stdout.trim(), 'fixture passed');
}

test('current-user DPAPI round-trips and atomically replaces a private credential', async (t) => {
  await exercise(t, String.raw`
    Assert-Rejected { Read-SavedReleasePassword $target } 'is missing'
    Write-SavedReleasePassword $target $secret
    Assert-Secret $plain
    $before = Get-Content -LiteralPath $target -Raw
    if ($before -notmatch '\A[0-9a-f]+\z' -or $before.Contains($plain)) { throw 'Unexpected ciphertext format' }
    Assert-Rejected { Write-SavedReleasePassword $target $replacement } 'already exists'
    $held = [IO.File]::Open($target, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
    try { Assert-Rejected { Write-SavedReleasePassword $target $replacement -Replace } 'Move' }
    finally { $held.Dispose() }
    if ((Get-Content -LiteralPath $target -Raw) -cne $before) { throw 'Failed replacement changed the original' }
    Assert-Secret $plain
    Write-SavedReleasePassword $target $replacement -Replace
    Assert-Secret $other
    if (@(Get-ChildItem -LiteralPath $directory -Force).Count -ne 1) { throw 'Temporary credential remained' }
  `);
});

test('a failure at credential publication preserves the old ciphertext at its fixed path', async (t) => {
  await exercise(t, String.raw`
    # Reproduce the documented partial result if the legacy API is used: the destination
    # is gone, the replacement is still at its temporary name, and Win32 reports error 1176.
    function Invoke-FixtureReplaceFile([string]$Destination) {
        [IO.File]::SetAttributes($Destination, [IO.FileAttributes]::Normal)
        [IO.File]::Delete($Destination)
        throw [IO.IOException]::new('Simulated ERROR_UNABLE_TO_MOVE_REPLACEMENT', -2147023720)
    }
    $source = (Get-Content -LiteralPath $InputScript -Raw).Replace(
        '[IO.File]::Replace($temporary, $Path, [NullString]::Value)', 'Invoke-FixtureReplaceFile $Path')
    . ([scriptblock]::Create($source))
    Write-SavedReleasePassword $target $secret
    $oldHash = (Get-FileHash -LiteralPath $target).Hash
    $oldAttributes = [IO.File]::GetAttributes($target)
    $publication = @{ attempted = $false }
    $destinationCheck = (Get-Command Test-ReleasePasswordDestination -CommandType Function).ScriptBlock
    function Test-ReleasePasswordDestination([string]$Path, [Security.Principal.SecurityIdentifier]$Owner, [switch]$Replace) {
        $existing = & $destinationCheck @PSBoundParameters
        $pending = @(Get-ChildItem -LiteralPath $directory -Filter '.release-password.*.tmp' -File -Force)
        if ($existing -and $Replace -and $pending.Count -eq 1) {
            # The validated, flushed temp is already present. Force the real rename to
            # fail at publication without blocking cleanup of the temporary file.
            $pendingPassword = Read-ReleaseCredentialFile $pending[0].FullName $Owner
            try { if ($pendingPassword.Length -ne $replacement.Length) { throw 'Unexpected pending credential' } }
            finally { $pendingPassword.Dispose() }
            [IO.File]::SetAttributes($Path, $oldAttributes -bor [IO.FileAttributes]::ReadOnly)
            $publication.attempted = $true
        }
        return $existing
    }
    try {
        Assert-Rejected { Write-SavedReleasePassword $target $replacement -Replace } 'Move|ERROR_UNABLE_TO_MOVE_REPLACEMENT'
    } finally {
        if ([IO.File]::Exists($target)) { [IO.File]::SetAttributes($target, $oldAttributes) }
    }
    if (-not $publication.attempted) { throw 'The fixture failed before the publication boundary' }
    if (-not [IO.File]::Exists($target)) { throw 'The old ciphertext disappeared from its fixed path' }
    if ((Get-FileHash -LiteralPath $target).Hash -ne $oldHash) { throw 'Failed publication changed the old ciphertext' }
    Assert-Secret $plain
    if (@(Get-ChildItem -LiteralPath $directory -Force).Count -ne 1) { throw 'Temporary credential remained' }
  `);
});

test('saved password storage rejects empty, corrupt, linked, and broadly accessible content', async (t) => {
  await exercise(t, String.raw`
    Write-SavedReleasePassword $target $secret
    $original = [IO.File]::ReadAllText($target)
    [IO.File]::WriteAllText($target, '')
    Assert-Rejected { Read-SavedReleasePassword $target } 'empty or invalid'
    [IO.File]::WriteAllText($target, 'not ciphertext')
    Assert-Rejected { Read-SavedReleasePassword $target } 'could not be decrypted'
    [IO.File]::WriteAllText($target, ('00' * $original.Length))
    Assert-Rejected { Read-SavedReleasePassword $target } 'could not be decrypted'
    [IO.File]::WriteAllText($target, $original)
    $item = Get-Item -LiteralPath $target
    $fileAcl = [IO.FileSystemAclExtensions]::GetAccessControl($item)
    $everyone = [Security.Principal.SecurityIdentifier]::new('S-1-1-0')
    $broadRule = [Security.AccessControl.FileSystemAccessRule]::new($everyone, 'Read', 'Allow')
    $fileAcl.AddAccessRule($broadRule)
    [IO.FileSystemAclExtensions]::SetAccessControl($item, $fileAcl)
    Assert-Rejected { Read-SavedReleasePassword $target } 'only to the current Windows user'
    Assert-Rejected { Write-SavedReleasePassword $target $replacement -Replace } 'only to the current Windows user'
    $fileAcl.RemoveAccessRuleSpecific($broadRule)
    [IO.FileSystemAclExtensions]::SetAccessControl($item, $fileAcl)
    $alias = Join-Path $directory 'other-name.dpapi'
    $null = New-Item -ItemType HardLink -Path $alias -Target $target
    Assert-Rejected { Read-SavedReleasePassword $alias } 'without links'
    [IO.File]::Delete($alias)
    $junction = Join-Path $FixtureRoot 'redirect'
    $null = New-Item -ItemType Junction -Path $junction -Target $directory
    try { Assert-Rejected { Read-SavedReleasePassword (Join-Path $junction 'release-password.dpapi') } 'without links' }
    finally { [IO.Directory]::Delete($junction) }
    Assert-Secret $plain
  `);
});

test('the secret reaches only the opted-in child environment, even when the tool fails', async (t) => {
  await exercise(t, String.raw`
    $tool = Join-Path $FixtureRoot 'tool fixture.cjs'
    $regular = Join-Path $FixtureRoot 'regular fixture.cjs'
    $arguments = @($tool, 'literal argument with "quotes"')
    $result = Invoke-ReleasePasswordProcess $Node $arguments $secret
    if ($result.exitCode -ne 37 -or $result.Count -ne 2 -or $result.certificateSha256) { throw 'Unexpected signing child result' }
    if (Test-Path -LiteralPath Env:SLIM_V1_KEYSTORE_PASSWORD) { throw 'Parent environment changed' }
    & $Node $regular
    if ($LASTEXITCODE -ne 0) { throw 'Ordinary process inherited signing password' }
    Assert-Rejected {
        Invoke-ReleasePasswordProcess (Join-Path $FixtureRoot 'absent.exe') @() $secret
    } 'Could not run the release signing tool'
    if (Test-Path -LiteralPath Env:SLIM_V1_KEYSTORE_PASSWORD) { throw 'Parent environment changed after startup failure' }
  `, async (root) => {
    await writeFile(path.join(root, 'tool fixture.cjs'), `
const secret = process.env.SLIM_V1_KEYSTORE_PASSWORD;
if (!/^[a-f0-9]{32} F"!$/.test(secret || '') ||
    process.argv.length !== 3 || process.argv[2] !== 'literal argument with "quotes"' ||
    process.argv.some(argument => argument.includes(secret))) process.exit(19);
process.stdout.write(secret.repeat(8000));
process.stderr.write(secret.repeat(8000));
process.exitCode = 37;
`);
    await writeFile(path.join(root, 'regular fixture.cjs'),
      'process.exitCode = Object.hasOwn(process.env, "SLIM_V1_KEYSTORE_PASSWORD") ? 18 : 0;');
  });
});

test('saved modes and the in-memory signing handoff reject incompatible or external callers', async (t) => {
  await exercise(t, String.raw`
    $signing = Join-Path $FixtureRoot 'scripts/signing.ps1'
    Assert-Rejected { & $signing -Action Release -UseSavedPassword -Silent } 'omit -Silent'
    Assert-Rejected { & $signing -Action SaveLocalPassword -Silent } 'omit -Silent'
    Assert-Rejected { & $signing -Action RecordRelease -UseSavedPassword } 'only with Release or VerifyIdentity'
    Assert-Rejected { & $signing -Action Release -ReplaceSavedPassword } 'only with SaveLocalPassword'
    Assert-Rejected { & $signing -Action Initialize -Silent -InternalPassword $secret } 'validated internal caller'
    $build = Join-Path $FixtureRoot 'scripts/build.ps1'
    Assert-Rejected { & $build -Mode Unsigned -InternalReleasePassword $secret } 'only accepted for ReleaseSigned'
    Assert-Rejected { & $build -Mode ReleaseSigned -InternalReleasePassword $secret } 'requires the local signing workflow'
    if (Test-Path -LiteralPath (Join-Path $FixtureRoot 'tools')) { throw 'Invalid parameters created project state' }
  `, async (root) => {
    await mkdir(path.join(root, 'scripts'));
    await mkdir(path.join(root, 'patches/slim-v1'), { recursive: true });
    for (const relative of ['scripts/signing.ps1', 'scripts/signing-input.ps1', 'scripts/build.ps1',
      'patches/slim-v1/toolchain-lock.json']) {
      await copyFile(relative, path.join(root, relative));
    }
  });
});
