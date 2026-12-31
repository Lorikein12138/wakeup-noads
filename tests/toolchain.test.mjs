import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { cp, mkdtemp, mkdir, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { assertCachePath, assertLockIsPortable, verifyToolchain } from '../scripts/toolchain.mjs';
import { applyPatchSpec } from '../scripts/patch.mjs';
import { methodInventoryFromSmali, readSmaliMethod } from './smali-helpers.mjs';

const projectRoot = path.resolve('.');
const lockPath = path.resolve('patches/slim-v1/toolchain-lock.json');
const cacheRoot = path.resolve('tools/_cache/slim-v1-review/fixtures');
const buildScript = await readFile('scripts/build.ps1', 'utf8');
const testScript = await readFile('scripts/test.ps1', 'utf8');
const preservationTest = await readFile('tests/teaching-preservation.test.mjs', 'utf8');
const signingScript = await readFile('scripts/signing.ps1', 'utf8');
const versionScript = await readFile('scripts/version.mjs', 'utf8');
const sha256 = (value) => createHash('sha256').update(value).digest('hex').toUpperCase();

async function listSmaliFiles(root, relative = '') {
  const entries = await readdir(path.join(root, relative), { withFileTypes: true });
  const files = [];
  for (const entry of entries) {
    const next = path.posix.join(relative.replaceAll('\\', '/'), entry.name);
    if (entry.isDirectory()) files.push(...await listSmaliFiles(root, next));
    else if (entry.isFile() && entry.name.endsWith('.smali')) files.push(next);
  }
  return files.sort();
}

async function fixtureProject(t) {
  await mkdir(cacheRoot, { recursive: true });
  const root = await mkdtemp(path.join(cacheRoot, 'toolchain path with spaces '));
  t.after(() => rm(root, { recursive: true, force: true }));
  const baseline = path.join(root, 'baseline', 'base.apk');
  const apktool = path.join(root, 'tools', 'apktool');
  const framework = path.join(root, 'tools', '_cache', 'apktool', '1.apk');
  const archive = path.join(root, 'tools', '_downloads', 'build-tools.zip');
  const install = path.join(root, 'tools', 'build-tools', 'zipalign.exe');
  await mkdir(path.dirname(baseline), { recursive: true });
  await mkdir(path.dirname(framework), { recursive: true });
  await mkdir(path.dirname(archive), { recursive: true });
  await mkdir(path.dirname(install), { recursive: true });
  await writeFile(baseline, 'fixture baseline');
  await writeFile(apktool, 'fixture apktool');
  await writeFile(framework, 'fixture framework');
  await writeFile(archive, 'fixture archive');
  for (const name of ['zipalign.exe', 'apksigner.bat', 'd8.bat', 'aapt.exe']) await writeFile(path.join(path.dirname(install), name), name);
  const { createHash } = await import('node:crypto');
  const hash = (file, algo = 'sha256') => createHash(algo).update(file).digest('hex').toUpperCase();
  const lock = {
    schemaVersion: 1,
    baseline: { path: 'baseline/base.apk', sha256: hash(Buffer.from('fixture baseline')) },
    apktool: { path: 'tools/apktool', sha256: hash(Buffer.from('fixture apktool')), framework: { path: 'tools/_cache/apktool/1.apk', sha256: hash(Buffer.from('fixture framework')) } },
    androidBuildTools: {
      version: '35.0.0', officialSha1: hash(Buffer.from('fixture archive'), 'sha1'), archiveSha256: hash(Buffer.from('fixture archive')),
      archivePath: 'tools/_downloads/build-tools.zip', installPath: 'tools/build-tools',
    },
  };
  const localLockPath = path.join(root, 'lock.json');
  await writeFile(localLockPath, JSON.stringify(lock));
  return { root, lock, localLockPath, baseline };
}

test('rejects a changed baseline APK before decode', async (t) => {
  const f = await fixtureProject(t);
  await writeFile(f.baseline, 'wrong baseline');
  await assert.rejects(verifyToolchain({ projectRoot: f.root, lockPath: f.localLockPath }), /baseline APK hash mismatch/);
});

test('rejects changed tool and archive hashes', async (t) => {
  const f = await fixtureProject(t);
  await writeFile(path.join(f.root, 'tools/apktool'), 'changed apktool');
  await assert.rejects(verifyToolchain({ projectRoot: f.root, lockPath: f.localLockPath, verifyAndroidTools: false }), /Apktool JAR hash mismatch/);
  const g = await fixtureProject(t);
  await writeFile(path.join(g.root, 'tools/_downloads/build-tools.zip'), 'changed archive');
  await assert.rejects(verifyToolchain({ projectRoot: g.root, lockPath: g.localLockPath }), /Android Build Tools official SHA-1 hash mismatch/);
});

test('handles project directories containing spaces', async (t) => {
  const f = await fixtureProject(t);
  const result = await verifyToolchain({ projectRoot: f.root, lockPath: f.localLockPath });
  assert.equal(result.projectRoot, f.root);
});

test('rejects cache paths outside tools/_cache', () => {
  assert.throws(() => assertCachePath(projectRoot, path.resolve('tools/_downloads/cache')), /outside tools\/_cache/);
  assert.throws(() => assertCachePath(projectRoot, path.resolve('reports/tmp')), /outside tools\/_cache/);
  assert.equal(assertCachePath(projectRoot, path.resolve('tools/_cache/tmp')), path.resolve('tools/_cache/tmp'));
});

test('checked-in toolchain lock is portable and has no secret fields', async () => {
  const lock = JSON.parse(await readFile(lockPath, 'utf8'));
  assert.equal(assertLockIsPortable(lock), true);
  assert.equal(/PLACEHOLDER/.test(JSON.stringify(lock)), false);
});

test('the locked v7.0.0 APK, patch spec, and default decoded cache share exact identity', async (t) => {
  const lock = JSON.parse(await readFile(lockPath, 'utf8'));
  const spec = JSON.parse(await readFile('patches/slim-v1/patch-spec.json', 'utf8'));
  const dependency = JSON.parse(await readFile('patches/slim-v1/teaching-dependencies.json', 'utf8'));
  const apkPath = path.resolve(lock.baseline.path);
  const apk = await readFile(apkPath);
  assert.equal(lock.baseline.path, 'baseline/wakeup-v7.0.0.apk');
  assert.equal(lock.baseline.versionName, '7.0.0');
  assert.equal(lock.baseline.versionCode, 590);
  assert.equal(apk.length, 30346637);
  assert.equal(sha256(apk), '5017C344177AC5DAB3B99A52EB57F0200691F10DB4AAB8DA78F956DA225B5C93');
  assert.equal(spec.baselineSha256, lock.baseline.sha256);
  assert.deepEqual(dependency.baseline, lock.baseline);
  assert.equal(dependency.baselineMethodInventory.baselineSha256, lock.baseline.sha256);
  const yml = await readFile('tools/_cache/slim-v1-decoded/apktool.yml', 'utf8');
  assert.match(yml, /^apkFileName: wakeup-v7\.0\.0\.apk$/m);
  assert.match(yml, /^  versionCode: 590$/m);
  assert.match(yml, /^  versionName: 7\.0\.0$/m);
  const decodedEntries = await readdir('tools/_cache/slim-v1-decoded', { withFileTypes: true });
  assert.equal(decodedEntries.filter((entry) => entry.isDirectory() && /^smali(?:_classes\d+)?$/.test(entry.name)).length, 5,
    'the locked APK decodes to exactly five DEX roots');
  const accepted = await verifyToolchain({ projectRoot, lockPath, verifyAndroidTools: false });
  assert.equal(accepted.baselineSha256, lock.baseline.sha256);
  const oldApkPaths = ['6.5.2', '6.5.4', '6.6.0', '6.6.2', '6.7.0', '6.7.2', '6.7.4', '6.7.6', '6.8.0', '6.8.2', '6.9.0', '6.9.2'].map((version) => 'baseline/wakeup-v' + version + '.apk');
  for (const oldApkPath of oldApkPaths) {
    await assert.rejects(verifyToolchain({ projectRoot, inputApkPath: path.resolve(oldApkPath), lockPath, verifyAndroidTools: false }), /baseline APK hash mismatch/);
  }

  const root = await mkdtemp(path.join(cacheRoot, 'baseline-rejects-before-patch-'));
  const fixtureParent = path.resolve(cacheRoot);
  assert.ok(root.startsWith(`${fixtureParent}${path.sep}`));
  t.after(() => rm(root, { recursive: true, force: true }));
  const sentinel = path.join(root, 'sentinel.bin');
  await writeFile(sentinel, Buffer.from('must remain unchanged'));
  for (const oldApkPath of oldApkPaths) {
    await assert.rejects(applyPatchSpec({
      root,
      specPath: path.resolve('patches/slim-v1/patch-spec.json'),
      baselineApkPath: path.resolve(oldApkPath),
    }), /baseline APK SHA-256 does not match patch spec/);
    assert.deepEqual(await readFile(sentinel), Buffer.from('must remain unchanged'));
    assert.deepEqual((await (await import('node:fs/promises')).readdir(root)).sort(), ['sentinel.bin']);
  }
});

test('production T22 patches the locked 7.0.0 metadata exactly and rejects stale or ambiguous inputs', async (t) => {
  const lock = JSON.parse(await readFile(lockPath, 'utf8'));
  const productionSpec = JSON.parse(await readFile('patches/slim-v1/patch-spec.json', 'utf8'));
  const operation = productionSpec.operations.find((item) => item.id === 'T22-E01-version-metadata');
  assert.ok(operation);
  assert.equal(operation.relativePath, 'apktool.yml');
  assert.equal(operation.fileScope, true);
  assert.equal(operation.expectedHits, 1);
  assert.equal(operation.expectedOriginal, '  versionCode: 590\n  versionName: 7.0.0');
  assert.equal(operation.replacement, '  versionCode: {{versionCode}}\n  versionName: {{releaseName}}');
  assert.equal(operation.finalAssertions[0].text, operation.replacement);

  const cacheYmlPath = path.resolve('tools/_cache/slim-v1-decoded/apktool.yml');
  const cacheYmlBytes = await readFile(cacheYmlPath);
  const cacheYml = cacheYmlBytes.toString('utf8');
  const anchor = '  versionCode: 590\n  versionName: 7.0.0';
  const normalize = (value) => value.replace(/\r\n/g, '\n');
  const withEnding = (value, ending) => normalize(value).replace(/\n/g, ending);
  const sourceLf = normalize(cacheYml);
  assert.equal(sourceLf.split(anchor).length - 1, 1);
  assert.match(sourceLf, /^  versionCode: 590$/m);
  assert.match(sourceLf, /^  versionName: 7\.0\.0$/m);
  assert.equal(lock.baseline.versionCode, 590);
  assert.equal(lock.baseline.versionName, '7.0.0');
  assert.equal(productionSpec.baselineSha256, lock.baseline.sha256);

  const makeFixture = async (label, source, localOperation = operation) => {
    await mkdir(cacheRoot, { recursive: true });
    const root = await mkdtemp(path.join(cacheRoot, 't22-' + label + '-'));
    assert.ok(root.startsWith(path.resolve(cacheRoot) + path.sep), 'T22 fixture is contained in tools/_cache');
    t.after(() => rm(root, { recursive: true, force: true }));
    const targetPath = path.join(root, 'apktool.yml');
    const specPath = path.join(root, 'patch-spec.json');
    const sentinelPath = path.join(root, 'sentinel.txt');
    await writeFile(targetPath, source);
    await writeFile(sentinelPath, 'sentinel must stay unchanged');
    await writeFile(specPath, JSON.stringify({
      schemaVersion: 1,
      applicationId: productionSpec.applicationId,
      operations: [JSON.parse(JSON.stringify(localOperation))],
    }));
    return { root, targetPath, specPath, sentinelPath };
  };

  for (const { label, ending, versionCode, releaseName } of [
    { label: 'lf-default', ending: '\n', versionCode: 590, releaseName: 'wakeup-noads-v7.0.0-r1' },
    { label: 'crlf-default', ending: '\r\n', versionCode: 590, releaseName: 'wakeup-noads-v7.0.0-r1' },
    { label: 'lf-explicit', ending: '\n', versionCode: 654, releaseName: 'wakeup-noads-v7.0.0-r2' },
    { label: 'crlf-explicit', ending: '\r\n', versionCode: 654, releaseName: 'wakeup-noads-v7.0.0-r2' },
  ]) {
    const original = withEnding(sourceLf, ending);
    const fixture = await makeFixture(label, original);
    const result = await applyPatchSpec({
      root: fixture.root, specPath: fixture.specPath, versionCode, releaseName,
    });
    const expected = withEnding(
      sourceLf.replace(anchor, '  versionCode: ' + versionCode + '\n  versionName: ' + releaseName),
      ending
    );
    assert.equal(result.operations.length, 1);
    assert.equal(result.operations[0].id, 'T22-E01-version-metadata');
    assert.equal(result.operations[0].count, 1);
    assert.equal(result.files.length, 1);
    assert.equal(await readFile(fixture.targetPath, 'utf8'), expected, label + ': independent full-file output');
    assert.equal(await readFile(fixture.sentinelPath, 'utf8'), 'sentinel must stay unchanged');
    const once = await readFile(fixture.targetPath);
    await assert.rejects(applyPatchSpec({
      root: fixture.root, specPath: fixture.specPath, versionCode, releaseName,
    }), /patch has already been applied/);
    assert.deepEqual(await readFile(fixture.targetPath), once, label + ': repeated application does not rewrite target');
    assert.equal(await readFile(fixture.sentinelPath, 'utf8'), 'sentinel must stay unchanged');
  }

  const oldAnchor = {
    ...operation,
    expectedOriginal: '  versionCode: 560\n  versionName: 6.7.0',
  };
  const invalidCases = [
    { label: 'old-spec-anchor', source: withEnding(sourceLf, '\n'), op: oldAnchor },
    { label: 'old-source-metadata', source: withEnding(sourceLf.replace(anchor, '  versionCode: 560\n  versionName: 6.7.0'), '\n'), op: operation },
    { label: 'previous-source-metadata', source: withEnding(sourceLf.replace(anchor, '  versionCode: 562\n  versionName: 6.7.2'), '\n'), op: operation },
    { label: '6.7.4-spec-anchor', source: withEnding(sourceLf, '\n'), op: { ...operation, expectedOriginal: '  versionCode: 563\n  versionName: 6.7.4' } },
    { label: '6.7.4-source-metadata', source: withEnding(sourceLf.replace(anchor, '  versionCode: 563\n  versionName: 6.7.4'), '\n'), op: operation },
    { label: '6.8.2-source-metadata', source: withEnding(sourceLf.replace(anchor, '  versionCode: 572\n  versionName: 6.8.2'), '\n'), op: operation },
    { label: 'wrong-source-code', source: withEnding(sourceLf.replace(anchor, '  versionCode: 570\n  versionName: 7.0.0'), '\n'), op: operation },
    { label: 'wrong-source-name', source: withEnding(sourceLf.replace(anchor, '  versionCode: 590\n  versionName: 6.8.0'), '\n'), op: operation },
    { label: 'duplicate-source-fragment', source: withEnding(sourceLf + anchor + '\n', '\n'), op: operation, expected: 2 },
  ];
  for (const { label, source, op, expected = 0 } of invalidCases) {
    const fixture = await makeFixture(label, source, op);
    const targetBefore = await readFile(fixture.targetPath);
    const sentinelBefore = await readFile(fixture.sentinelPath);
    await assert.rejects(applyPatchSpec({
      root: fixture.root, specPath: fixture.specPath, versionCode: 590, releaseName: 'wakeup-noads-v7.0.0-r1',
    }), new RegExp('expected 1 original fragment\\(s\\), found ' + expected));
    assert.deepEqual(await readFile(fixture.targetPath), targetBefore, label + ': target is unchanged');
    assert.deepEqual(await readFile(fixture.sentinelPath), sentinelBefore, label + ': sentinel is unchanged');
  }

  const atomicRoot = await mkdtemp(path.join(cacheRoot, 't22-atomic-failure-'));
  assert.ok(atomicRoot.startsWith(path.resolve(cacheRoot) + path.sep), 'atomic failure fixture is contained in tools/_cache');
  t.after(() => rm(atomicRoot, { recursive: true, force: true }));
  const firstPath = path.join(atomicRoot, 'first.txt');
  const secondPath = path.join(atomicRoot, 'second.txt');
  const atomicSpecPath = path.join(atomicRoot, 'patch-spec.json');
  await writeFile(firstPath, 'first-original');
  await writeFile(secondPath, 'second-original');
  await writeFile(atomicSpecPath, JSON.stringify({
    schemaVersion: 1,
    applicationId: productionSpec.applicationId,
    operations: [
      { id: 'T22-atomic-first', evidence: 'E01', relativePath: 'first.txt', fileScope: true, expectedOriginal: 'first-original', replacement: 'first-patched', expectedHits: 1 },
      { id: 'T22-atomic-second', evidence: 'E01', relativePath: 'second.txt', fileScope: true, expectedOriginal: 'wrong-original', replacement: 'second-patched', expectedHits: 1 },
    ],
  }));
  await assert.rejects(applyPatchSpec({ root: atomicRoot, specPath: atomicSpecPath }), /T22-atomic-second: expected 1 original fragment\(s\), found 0/);
  assert.equal(await readFile(firstPath, 'utf8'), 'first-original', 'a previously planned file remains unchanged after a later planning failure');
  assert.equal(await readFile(secondPath, 'utf8'), 'second-original');

  assert.deepEqual(await readFile(cacheYmlPath), cacheYmlBytes, 'production default decoded cache is never written');
});

test('the 7.0.0 teaching ledger is recomputed and independently covers every route and school class', async () => {
  const lock = JSON.parse(await readFile(lockPath, 'utf8'));
  const dependency = JSON.parse(await readFile('patches/slim-v1/teaching-dependencies.json', 'utf8'));
  const decodedRoot = path.resolve('tools/_cache/slim-v1-decoded');
  const inventory = [];
  for (const entry of dependency.baselineMethodInventory.files) {
    const source = await readFile(path.join(decodedRoot, entry.path), 'utf8');
    const parsed = methodInventoryFromSmali(source, entry.path);
    inventory.push({
      path: entry.path,
      classDescriptor: parsed.classDescriptor,
      classFlags: parsed.classFlags,
      normalizedClassSha256: parsed.normalizedClassSha256,
      sourceSha256: parsed.sourceSha256,
      methods: parsed.methods,
    });
  }
  assert.deepEqual(inventory, dependency.baselineMethodInventory.files);
  assert.deepEqual(dependency.protectedFiles, inventory.map(({ path: relative }) => relative));
  const methods = inventory.flatMap((entry) => entry.methods);
  assert.equal(inventory.length, 381);
  assert.equal(methods.length, 2331);
  assert.equal(methods.reduce((sum, method) => sum + method.invokeEdges.length, 0), 10705);
  assert.equal(methods.reduce((sum, method) => sum + method.dynamicInvokeInstructions.length, 0), 0);
  assert.equal(dependency.baselineMethodInventory.fileCount, inventory.length);
  assert.equal(dependency.baselineMethodInventory.methodCount, methods.length);
  assert.equal(dependency.baselineMethodInventory.invokeEdgeCount, 10705);
  assert.equal(dependency.baselineMethodInventory.dynamicInvokeSiteCount, 0);
  assert.equal(sha256(Buffer.from(JSON.stringify(inventory))), dependency.methodInventorySha256);
  assert.equal(dependency.methodInventorySha256, '536690AADA8AF7C21705408F563CA7C2EEDB4AFB463A42622F911B5B5615C7B9');
  assert.equal(dependency.baseline.sha256, lock.baseline.sha256);

  const protectedPaths = new Set(dependency.protectedFiles);
  const schoolRoot = dependency.teachingDependencies.schoolClientRoot;
  const schoolFiles = await listSmaliFiles(decodedRoot, schoolRoot);
  assert.equal(schoolFiles.length, 351, 'school files are independently enumerated from the complete decoded tree');
  assert.equal(dependency.teachingDependencies.schoolClientFileCount, schoolFiles.length);
  const actualSchoolClasses = [];
  for (const relative of schoolFiles) {
    const source = await readFile(path.join(decodedRoot, relative), 'utf8');
    const parsed = methodInventoryFromSmali(source, relative);
    actualSchoolClasses.push(parsed.classDescriptor);
    assert.ok(protectedPaths.has(relative), `${relative} is protected independently of the manifest class list`);
  }
  assert.deepEqual([...actualSchoolClasses].sort(), [...dependency.teachingDependencies.schoolClientClasses].sort());

  const referencedSmaliPaths = new Set();
  const collectSmaliPaths = (value) => {
    if (!value || typeof value !== 'object') return;
    if (Array.isArray(value)) { for (const item of value) collectSmaliPaths(item); return; }
    if (typeof value.path === 'string' && /^smali_classes[2-5]\//.test(value.path) && value.path.endsWith('.smali')) referencedSmaliPaths.add(value.path);
    for (const item of Object.values(value)) collectSmaliPaths(item);
  };
  collectSmaliPaths(dependency.routeEntrypoints);
  collectSmaliPaths(dependency.cryptoLifecycle);
  for (const relative of referencedSmaliPaths) assert.ok(protectedPaths.has(relative), `${relative} ABI or route reference is protected`);

  const native = dependency.cryptoLifecycle.nativeBaseutil;
  const nativeBytes = await readFile(path.join(decodedRoot, native.libraryPath));
  assert.equal(sha256(nativeBytes), native.sha256);
});

test('production main and identity specs apply every 7.0.0 operation atomically to copied baseline targets', async (t) => {
  const lock = JSON.parse(await readFile(lockPath, 'utf8'));
  const patchSpec = JSON.parse(await readFile('patches/slim-v1/patch-spec.json', 'utf8'));
  const identitySpec = JSON.parse(await readFile('patches/slim-v1/package-identity-spec.json', 'utf8'));
  const allOperations = [...patchSpec.operations, ...identitySpec.operations];
  const targetPaths = [...new Set(allOperations.map(({ relativePath }) => relativePath))].sort();
  const baselineApkPath = path.resolve(lock.baseline.path);
  assert.equal(patchSpec.operations.length, 399);
  assert.equal(identitySpec.operations.length, 41);
  const authority24 = identitySpec.operations.findIndex(({ id }) => id === 'T18-E01-authority-24');
  assert.deepEqual(identitySpec.operations.slice(authority24 + 1, authority24 + 3).map(({ id }) => id),
    ['T18-E01-authority-25', 'T18-E01-authority-26']);
  for (const [offset, suffix] of ['FanTiApkProvider', 'adn.hc.fileProvider'].entries()) {
    const operation = identitySpec.operations[authority24 + 1 + offset];
    assert.deepEqual(operation, { ...identitySpec.operations[authority24],
      id: 'T18-E01-authority-' + (25 + offset),
      expectedOriginal: 'android:authorities="com.suda.yzune.wakeupschedule.' + suffix + '"',
      replacement: 'android:authorities="{{applicationId}}.' + suffix + '"',
      expectedHits: 1,
    });
  }

  assert.ok(patchSpec.operations.some(({ id }) => id === 'T05-E02-prune-hotfix-task-dependencies'));
  assert.ok(targetPaths.includes('smali_classes4/o0o0OoO0.2/o000Oo0.smali'));

  async function copyTargets(t, suffix) {
    await mkdir(cacheRoot, { recursive: true });
    const root = await mkdtemp(path.join(cacheRoot, `production-spec-${suffix}-`));
    assert.ok(root.startsWith(`${path.resolve(cacheRoot)}${path.sep}`), 'production fixture stays under tools/_cache');
    t.after(() => rm(root, { recursive: true, force: true }));
    for (const relative of targetPaths) {
      const target = path.join(root, relative);
      await mkdir(path.dirname(target), { recursive: true });
      await cp(path.join('tools/_cache/slim-v1-decoded', relative), target);
    }
    const snapshot = new Map();
    for (const relative of targetPaths) snapshot.set(relative, await readFile(path.join(root, relative)));
    return { root, snapshot };
  }

  const fixture = await copyTargets(t, 'success');
  const result = await applyPatchSpec({
    root: fixture.root,
    specPath: path.resolve('patches/slim-v1/patch-spec.json'),
    baselineApkPath,
    versionCode: 590,
    releaseName: 'wakeup-noads-v7.0.0-r1',
  });
  assert.deepEqual(result.operations.map(({ id }) => id).sort(), allOperations.map(({ id }) => id).sort());
  for (const operation of allOperations) {
    const applied = result.operations.find(({ id }) => id === operation.id);
    assert.equal(applied.count, operation.expectedHits ?? 1, `${operation.id} hit count`);
  }
  assert.deepEqual(result.files.map(({ relativePath }) => relativePath).sort(),
    targetPaths, 'every changed production target is reported once');
  assert.equal(result.operations.length, 440);
  const nibbleOperands = /^(invoke-(virtual|super|direct|static|interface|polymorphic|custom)|filled-new-array|iget[a-z-]*|iput[a-z-]*|instance-of|new-array|move|move-object|move-wide|neg-[a-z]+|not-[a-z]+|(int|long|float|double)-to-[a-z]+|array-length|[a-z-]+\/2addr|if-(eq|ne|lt|ge|gt|le)|const\/4)$/;
  for (const relative of targetPaths) {
    let open = false;
    let locals = null;
    const lines = (await readFile(path.join(fixture.root, relative), 'utf8')).split(/\r?\n/);
    for (const [index, line] of lines.entries()) {
      if (/^\.method\s/.test(line)) {
        assert.ok(!open, `${relative} opens a method inside another method`);
        open = true;
        locals = null;
      } else if (/^\.end method\s*$/.test(line)) {
        assert.ok(open, `${relative} has an orphan .end method`);
        open = false;
      } else if (open) {
        const declared = line.match(/^\s*\.locals\s+(\d+)\s*$/);
        if (declared) locals = Number(declared[1]);
        const instruction = line.trim().match(/^([a-z0-9/-]+)\s+(.*)$/);
        if (!instruction || !nibbleOperands.test(instruction[1])) continue;
        const operands = instruction[2].startsWith('{') ? instruction[2].slice(1, instruction[2].indexOf('}')) : instruction[2];
        for (const operand of operands.split(',')) {
          const parsed = operand.trim().match(/^([vp])(\d+)$/);
          if (!parsed) continue;
          const [, kind, number] = parsed;
          if (kind === 'p' && locals === null) continue;
          const register = kind === 'v' ? Number(number) : locals + Number(number);
          assert.ok(register <= 15, `${relative}:${index + 1} uses ${kind}${number} in a 4-bit register operand`);
        }
      }
    }
    assert.ok(!open, `${relative} ends inside a method`);
  }

  const afterSuccess = new Map();
  for (const relative of targetPaths) afterSuccess.set(relative, await readFile(path.join(fixture.root, relative)));
  await assert.rejects(applyPatchSpec({
    root: fixture.root,
    specPath: path.resolve('patches/slim-v1/patch-spec.json'),
    baselineApkPath,
    versionCode: 590,
    releaseName: 'wakeup-noads-v7.0.0-r1',
  }), /patch has already been applied/);
  for (const relative of targetPaths) assert.deepEqual(await readFile(path.join(fixture.root, relative)), afterSuccess.get(relative), `${relative} stays unchanged on repeat`);

  const oldApkFixture = await copyTargets(t, 'old-apk-rejection');
  await assert.rejects(applyPatchSpec({
    root: oldApkFixture.root,
    specPath: path.resolve('patches/slim-v1/patch-spec.json'),
    baselineApkPath: path.resolve('baseline/wakeup-v6.5.4.apk'),
    versionCode: 590,
    releaseName: 'wakeup-noads-v7.0.0-r1',
  }), /baseline APK SHA-256 does not match patch spec/);
  for (const relative of targetPaths) assert.deepEqual(await readFile(path.join(oldApkFixture.root, relative)), oldApkFixture.snapshot.get(relative), `${relative} stays unchanged after wrong APK`);

  const wrongAnchorFixture = await copyTargets(t, 'wrong-anchor-rejection');
  const wrongAnchorSpec = {
    ...patchSpec,
    operations: patchSpec.operations.map((operation, index) => index === 0
      ? { ...operation, expectedMethodSha256: 'F'.repeat(64) }
      : operation),
  };
  const wrongAnchorPath = path.join(wrongAnchorFixture.root, 'wrong-anchor-spec.json');
  await writeFile(wrongAnchorPath, JSON.stringify(wrongAnchorSpec));
  await cp('patches/slim-v1/package-identity-spec.json', path.join(wrongAnchorFixture.root, 'package-identity-spec.json'));
  await assert.rejects(applyPatchSpec({
    root: wrongAnchorFixture.root,
    specPath: wrongAnchorPath,
    baselineApkPath,
    versionCode: 590,
    releaseName: 'wakeup-noads-v7.0.0-r1',
  }), /T04-E04-hot-splash: method SHA-256 changed/);
  for (const relative of targetPaths) assert.deepEqual(await readFile(path.join(wrongAnchorFixture.root, relative)), wrongAnchorFixture.snapshot.get(relative), `${relative} stays unchanged after wrong anchor`);
});

test('all three build input readers bind the same actual version script and default code follows the lock', async () => {
  const lock = JSON.parse(await readFile(lockPath, 'utf8'));
  const versionHash = sha256(Buffer.from(versionScript));
  assert.match(buildScript, /versionScript = Get-Sha256 \(Join-Path \$PSScriptRoot 'version\.mjs'\)/);
  assert.match(signingScript, /versionScript = Get-FileSha256 \(Join-Path \$ProjectRoot 'scripts\/version\.mjs'\)/);
  assert.match(preservationTest, /versionScript: await fileSha256\('scripts\/version\.mjs'\)/);
  assert.equal(sha256(await readFile('scripts/version.mjs')), versionHash);
  assert.match(buildScript, /\[int\]\$VersionCode,?[\s\S]*?if \(-not \$PSBoundParameters\.ContainsKey\('VersionCode'\)\) \{ \$VersionCode = \[int\]\$Lock\.baseline\.versionCode \}/);
  assert.match(buildScript, /\[ValidateRange\(1, 2100000000\)\]\s+\[int\]\$VersionCode/);
});

test('Build Tools metadata uses a validated cache only when the HTTPS request throws', async (t) => {
  await mkdir(cacheRoot, { recursive: true });
  const root = await mkdtemp(path.join(cacheRoot, 'sdk-metadata-'));
  assert.equal(path.dirname(root), cacheRoot);
  t.after(() => rm(root, { recursive: true, force: true }));

  const runner = path.join(root, 'metadata.ps1');
  await writeFile(runner, `param($BuildScript, $Root, $LockPath, $Remote)
$ErrorActionPreference = 'Stop'
$Lock = Get-Content -LiteralPath $LockPath -Raw | ConvertFrom-Json
$tokens = $null; $errors = $null
$ast = [Management.Automation.Language.Parser]::ParseFile($BuildScript, [ref]$tokens, [ref]$errors)
if ($errors.Count) { throw 'Build script has AST errors' }
foreach ($name in @('Assert-WithinPath', 'Assert-OfficialBuildToolsMetadata')) {
    $definition = $ast.Find({ param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq $name }, $true)
    if (-not $definition) { throw "Missing production function: $name" }
    Invoke-Expression $definition.Extent.Text
}
function Invoke-WebRequest {
    [CmdletBinding()]
    param($Uri, $OutFile)
    if ($Uri -cne 'https://dl.google.com/android/repository/repository2-1.xml') { throw 'Unexpected SDK metadata URL' }
    Write-Output 'Fixture HTTPS request attempted'
    if ($Remote -eq 'throw') {
        Set-Content -LiteralPath $OutFile -Value 'partial download'
        throw 'fixture TLS EOF'
    }
    Copy-Item -LiteralPath $Remote -Destination $OutFile
}
Assert-OfficialBuildToolsMetadata
`);
  const { androidBuildTools: locked } = JSON.parse(await readFile(lockPath, 'utf8'));
  const archiveName = new URL(locked.packageUrl).pathname.split('/').at(-1);
  const xml = `<sdk:sdk-repository xmlns:sdk="http://schemas.android.com/sdk/android/repo/repository2/01">
  <remotePackage path="build-tools;35.0.0">
    <archives><archive><complete>
      <url>${archiveName}</url><checksum>${locked.officialSha1}</checksum><size>${locked.archiveSize}</size>
    </complete><host-os>windows</host-os></archive></archives>
  </remotePackage>
</sdk:sdk-repository>`;
  const goodCache = xml + '\n<!-- existing cache -->';
  const cases = [
    { name: 'request failure falls back', cached: goodCache, fallback: true },
    { name: 'request failure without cache', error: /fixture TLS EOF/ },
    { name: 'cached URL mismatch', cached: xml.replace(archiveName, 'other.zip'), error: /Build Tools|Windows archive/, fallback: true },
    { name: 'cached SHA-1 mismatch', cached: xml.replace(locked.officialSha1, '0'.repeat(40)), error: /does not match the locked/, fallback: true },
    { name: 'cached size mismatch', cached: xml.replace(String(locked.archiveSize), '1'), error: /does not match the locked/, fallback: true },
    { name: 'malformed remote response', cached: goodCache, remote: xml + '<broken/>', error: /multiple root elements/i },
    { name: 'remote lock mismatch', cached: goodCache, remote: xml.replace(String(locked.archiveSize), '1'), error: /does not match the locked/ },
    { name: 'remote size must be an integer', cached: goodCache, remote: xml.replace(String(locked.archiveSize), String(locked.archiveSize - 0.4)), error: /does not match the locked/ },
    { name: 'valid remote refreshes cache', cached: goodCache, remote: xml },
  ];
  for (const { name, cached, remote, error, fallback } of cases) {
    const fixture = await mkdtemp(path.join(root, 'case-'));
    const cache = path.join(fixture, 'tools', '_cache');
    await mkdir(cache, { recursive: true });
    const metadata = path.join(cache, 'android-repository2-1.xml');
    const response = path.join(fixture, 'response.xml');
    if (cached !== undefined) await writeFile(metadata, cached);
    if (remote !== undefined) await writeFile(response, remote);

    const result = spawnSync('pwsh', [
      '-NoProfile', '-File', runner, path.resolve('scripts/build.ps1'), fixture, lockPath, remote === undefined ? 'throw' : response,
    ], { encoding: 'utf8', timeout: 30_000 });
    assert.ifError(result.error);
    assert.match(result.stdout, /Fixture HTTPS request attempted/, name);
    if (fallback) assert.match(result.stdout, /using cached Google SDK metadata/i, name);
    else assert.doesNotMatch(result.stdout, /using cached Google SDK metadata/i, name);
    if (error) {
      assert.equal(result.status, 1, name);
      assert.match(result.stderr, error, name);
    } else {
      assert.equal(result.status, 0, `${name}: ${result.stderr}`);
      assert.equal(result.stderr, '', name);
    }
    assert.deepEqual(await readdir(cache), cached === undefined ? [] : [path.basename(metadata)], name);
    if (cached !== undefined) assert.equal(await readFile(metadata, 'utf8'), !error && remote !== undefined ? remote : cached, name);
  }
});

test('the runtime installer preserves official DEX roots and rejects invalid layouts before copying', async (t) => {
  await mkdir(cacheRoot, { recursive: true });
  const root = await mkdtemp(path.join(cacheRoot, 'runtime-install-'));
  const fixtureParent = path.resolve(cacheRoot) + path.sep;
  assert.ok(root.startsWith(fixtureParent));
  t.after(() => rm(root, { recursive: true, force: true }));
  const runner = path.join(root, 'install.ps1');
  await writeFile(runner, `param($BuildScript, $Helper, $Decoded, [int]$DexCount, [string]$InvalidDex)
$ErrorActionPreference = 'Stop'
$tokens = $null; $errors = $null
$ast = [Management.Automation.Language.Parser]::ParseFile($BuildScript, [ref]$tokens, [ref]$errors)
if ($errors.Count) { throw 'Build script has AST errors' }
$functions = @($ast.FindAll({ param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -in ('Get-OfficialSmaliRoots', 'Install-RuntimeSmali') }, $true))
if ($functions.Count -ne 2) { throw 'Expected the production installer and DEX layout reader' }
foreach ($function in $functions) { Invoke-Expression $function.Extent.Text }
$apkPath = [IO.Path]::ChangeExtension($Decoded, '.apk')
$archive = [IO.Compression.ZipFile]::Open($apkPath, [IO.Compression.ZipArchiveMode]::Create)
try {
    for ($number = 1; $number -le $DexCount; $number++) {
        if ($InvalidDex -eq 'gap' -and $number -eq 3) { continue }
        $entry = if ($number -eq 1) { 'classes.dex' } else { "classes$number.dex" }
        $null = $archive.CreateEntry($entry)
    }
    if ($InvalidDex -eq 'duplicate') { $null = $archive.CreateEntry('classes2.dex') }
} finally {
    $archive.Dispose()
}
try {
    Install-RuntimeSmali -HelperSmali $Helper -Decoded $Decoded -ApkPath $apkPath
} finally {
    [IO.File]::Delete($apkPath)
}
foreach ($file in Get-ChildItem -LiteralPath $Helper,$Decoded -Recurse -Filter '*.smali' -File) {
    $exclusive = [IO.File]::Open($file.FullName, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::None)
    $exclusive.Dispose()
}
`);
  const treeDigest = async (directory) => {
    const rows = [];
    const walk = async (relative = '') => {
      for (const entry of (await readdir(path.join(directory, relative), { withFileTypes: true })).sort((a, b) => a.name.localeCompare(b.name))) {
        const next = path.join(relative, entry.name);
        rows.push([next.replaceAll('\\', '/'), entry.isDirectory() ? 'directory' : sha256(await readFile(path.join(directory, next)))]);
        if (entry.isDirectory()) await walk(next);
      }
    };
    await walk();
    return sha256(Buffer.from(JSON.stringify(rows)));
  };
  const cases = [
    { kind: 'old-layout', dexCount: 8 },
    { kind: 'new-layout', dexCount: 7 },
    { kind: 'class-collision', dexCount: 7, error: /collides with an original DEX class/ },
    { kind: 'occupied-directory', dexCount: 8, error: /smali_classes9 already exists/ },
    { kind: 'occupied-file', dexCount: 7, error: /smali_classes8 already exists/ },
    { kind: 'missing-root', dexCount: 8, error: /Decoded baseline DEX roots do not match/ },
    { kind: 'zip-gap', dexCount: 7, invalidDex: 'gap', error: /DEX entries must be contiguous/ },
    { kind: 'duplicate-entry', dexCount: 8, invalidDex: 'duplicate', error: /DEX entries must be contiguous/ },
    { kind: 'wrong-descriptor', dexCount: 7, error: /path does not match its descriptor/ },
  ];
  for (const { kind, dexCount, error, invalidDex = '' } of cases) {
    const fixture = path.join(root, kind);
    const decoded = path.join(fixture, 'decoded');
    const helper = path.join(fixture, 'helper');
    for (let number = 1; number <= dexCount; number++) {
      if (kind !== 'missing-root' || number !== 3) {
        await mkdir(path.join(decoded, number === 1 ? 'smali' : `smali_classes${number}`), { recursive: true });
      }
    }
    const lastOfficialDex = path.join(decoded, `smali_classes${dexCount}`);
    const runtimeDex = path.join(decoded, `smali_classes${dexCount + 1}`);
    await mkdir(path.join(lastOfficialDex, 'official'));
    await mkdir(path.join(helper, 'fixture'), { recursive: true });
    const original = '.class public Lofficial/Keep;\n.super Ljava/lang/Object;\n';
    await writeFile(path.join(lastOfficialDex, 'official', 'Keep.smali'), original);
    await writeFile(path.join(helper, 'fixture', 'Runtime.smali'), `.class public Lfixture/${kind === 'wrong-descriptor' ? 'Other' : 'Runtime'};\n.super Ljava/lang/Object;\n`);
    if (kind === 'class-collision') {
      await writeFile(path.join(lastOfficialDex, 'official', 'UnexpectedPath.smali'), '.class public Lfixture/Runtime;\n.super Ljava/lang/Object;\n');
    }
    if (kind === 'occupied-directory') {
      await mkdir(runtimeDex);
      await writeFile(path.join(runtimeDex, 'sentinel'), 'unchanged');
    }
    if (kind === 'occupied-file') await writeFile(runtimeDex, 'unchanged');
    const before = await treeDigest(fixture);
    const result = spawnSync('pwsh', ['-NoProfile', '-File', runner, path.resolve('scripts/build.ps1'), helper, decoded, String(dexCount), invalidDex], { encoding: 'utf8' });
    if (!error) {
      assert.equal(result.status, 0, result.stderr);
      assert.equal(result.stderr, '');
      assert.equal(await readFile(path.join(lastOfficialDex, 'official', 'Keep.smali'), 'utf8'), original);
      assert.equal(await readFile(path.join(runtimeDex, 'fixture', 'Runtime.smali'), 'utf8'), await readFile(path.join(helper, 'fixture', 'Runtime.smali'), 'utf8'));
    } else {
      assert.notEqual(result.status, 0, kind);
      assert.match(result.stderr, error, kind);
      assert.equal(await treeDigest(fixture), before, `${kind} rejects before any tree mutation`);
    }
  }
});

test('PreSignCheck and ReleaseSigned share the aligned-APK roundtrip preservation gate', () => {
  assert.match(buildScript, /ValidateSet\('Unsigned', 'ReleaseSigned', 'PreSignCheck'\)/);
  assert.match(buildScript, /if \(\$Mode -eq 'PreSignCheck'\)[\s\S]*?Invoke-RoundtripPreservationAudit \$alignedApk \$work 'pre-sign'/);
  assert.match(buildScript, /\$preSignStage = Invoke-RoundtripPreservationAudit \$alignedApk/);
  assert.match(buildScript, /Invoke-RoundtripPreservationAudit \$signedApk .* 'signed'/);
  assert.doesNotMatch(buildScript, /verified-decoded/);
  assert.match(buildScript, /Invoke-CandidatePreservationAudit \$decodedRoot[\s\S]*?finally \{\s*Remove-CacheTree \$decodedRoot/);
  assert.match(buildScript, /if \(\$buildSucceeded -and \$Mode -ne 'PreSignCheck'\) \{\s*Remove-CacheTree \$work/);
  assert.match(buildScript, /signedPayloadHashes[\s\S]*?protectedPayloadHashes/);
  assert.match(buildScript, /patchResultPath = \[IO\.Path\]::GetFullPath/);
  assert.match(buildScript, /stage = \$Stage[\s\S]*?success = \$false[\s\S]*?normalizationVersion =/);
  assert.match(buildScript, /\$metadata\.success = \$true[\s\S]*Write-AtomicJson \$metadataPath \$metadata/);
});

test('build and test runners leave CPU headroom for the desktop', () => {
  for (const script of [buildScript, testScript]) {
    // The limits must be in place before any child process (Node, Java, aapt2) is started.
    const firstChild = script.search(/Resolve-Path \(Join-Path \$PSScriptRoot/);
    const limits = script.slice(0, firstChild);
    assert.match(limits, /\$Runner\.PriorityClass = \[Diagnostics\.ProcessPriorityClass\]::BelowNormal/);
    assert.match(limits, /\$CpuLimit = \[Math\]::Max\(1, \[Math\]::Min\(63, \[int\]\[Math\]::Floor\(\[Environment\]::ProcessorCount \/ 2\)\)\)/);
    assert.match(limits, /\$Runner\.ProcessorAffinity = \[IntPtr\]\(\(1L -shl \$CpuLimit\) - 1\)/);
  }
  assert.match(testScript, /\$WorkerLimit = \[Math\]::Max\(1, \[Math\]::Min\(4, \[int\]\[Math\]::Floor\(\$CpuLimit \/ 2\)\)\)/);
  assert.match(testScript, /& \$Node '--test' "--test-concurrency=\$WorkerLimit" @files/);
});

test('production preservation metadata is explicit, stage-bound, and restored after each suite', () => {
  assert.match(testScript, /CandidateMetadataPath/);
  assert.match(testScript, /SLIM_CANDIDATE_METADATA_PATH/);
  assert.match(testScript, /\$oldCandidateMetadataPath/);
  assert.match(testScript, /Remove-Item Env:SLIM_CANDIDATE_METADATA_PATH/);
  assert.match(preservationTest, /Production candidate metadata is missing or invalid/);
  assert.match(preservationTest, /candidate metadata is bound to the requested build stage/);
  assert.match(preservationTest, /candidateMetadata\.inputHashes, inputSnapshot\.inputHashes/);
  assert.match(preservationTest, /candidateMetadata\.candidatePurpose, candidatePurpose/);
});

test('school entry selection reaches the original parser through an internal activity', async () => {
  const decoded = path.resolve('tools/_cache/slim-v1-decoded');
  const dependency = JSON.parse(await readFile('patches/slim-v1/teaching-dependencies.json', 'utf8'));
  const route = async (id) => {
    const { source } = dependency.routeEntrypoints.find((entry) => entry.id === id) ?? {};
    assert.ok(source && dependency.protectedFiles.includes(source.path), id + ' is protected');
    return readSmaliMethod(decoded, source.path, source.classDescriptor, source.methodDescriptor);
  };
  const manifest = await readFile(path.join(decoded, 'AndroidManifest.xml'), 'utf8');
  const activity = manifest.match(/<activity\b[^>]*ScheduleImportSchoolLinkActivity"[^>]*>/g);
  assert.equal(activity?.length, 1);
  assert.match(activity[0], /android:exported="false"/);
  const dispatch = await route('school-entry-dispatch');
  assert.match(dispatch, /->getEntries\(\)[\s\S]*->isEmpty\(\)Z[\s\S]*if-eqz v1, :cond_3[\s\S]*->getUrl\(\)[\s\S]*->isBlank\([\s\S]*o00O0O;->OooO0O0\([\s\S]*->OooO00o\([\s\S]*return-void/);
  assert.match(dispatch, /:cond_3\s+move-object[\s\S]*->singleOrNull\([\s\S]*if-eqz p1, :cond_4/);
  for (const type of [2, 3]) {
    assert.ok(dispatch.includes('const/4 v0, 0x' + type));
    assert.match(dispatch, new RegExp('getNetworkType\\(\\)I[\\s\\S]*?const/4 v0, 0x' + type + '\\s+(?:\\.line \\d+\\s+)*if-eq p2, v0, :cond_4'));
  }
  assert.match(dispatch, /invoke-virtual \{p2, p0, v3, v4, p1\}, Lo0oo00o\/o00O0O;->OooO00o\([\s\S]*goto :goto_0[\s\S]*:cond_4[\s\S]*o00Oo0;->createIntent\([\s\S]*:goto_0[\s\S]*->OooO00o\(/);
  assert.match(await route('school-link-intent'), /ScheduleImportSchoolLinkActivity;[\s\S]*"schedule_import_school_link_args"/);
  assert.match(await route('school-link-selection'), /ScheduleImportSchoolLinkArgs;->OooO0O0\(\)I[\s\S]*invoke-virtual \{p4, p0, p1, p2, p3\}, Lo0oo00o\/o00O0O;->OooO00o\([\s\S]*->OooO00o\(/);
  assert.match(await route('school-parser-arguments'), /SchoolEntry;->getUrl\(\)[\s\S]*SchoolInfo;->getUrl\(\)[\s\S]*->createParserIntent\(/);
  assert.match(await route('school-parser-intent'), /ScheduleImportLoginActivity;[\s\S]*"ziyan"[\s\S]*"ziyanV2"[\s\S]*"tableId"[\s\S]*"url"/);
});
