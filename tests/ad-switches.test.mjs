import test from 'node:test';
import assert from 'node:assert/strict';
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { applyPatchSpec } from '../scripts/patch.mjs';
import { readSmaliMethod } from './smali-helpers.mjs';

const cacheRoot = path.resolve('tools/_cache/slim-v1-decoded');
const fixtureRoot = path.resolve('tools/_cache/slim-v1-review/fixtures');
const e04 = 'smali_classes6/o0OOo000/OooO0OO.smali';
const e23 = 'smali_classes6/o0OOOoo.1/o0OOO0o.smali';
const e04Class = 'Lo0OOo000/OooO0OO;';
const e23Class = 'Lo0OOOoo/o0OOO0o;';
const specPath = path.resolve('patches/slim-v1/patch-spec.json');

const configFile = 'smali_classes6/o0Oo00o0/OooO0O0.smali';
const callbackFile = 'smali_classes6/o0OOOoo.1/o00oO0o.smali';

function assertReturn(body, value, resultType) {
  assert.match(body, new RegExp(`const/4 v0, ${value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}`));
  assert.match(body, resultType === 'V' ? /return-void\n\.end method/ : /return v0\n\.end method/);
}

async function assertAdPatches(root) {
  for (const name of ['OooO00o', 'OooO0O0', 'OooO0OO']) {
    const method = await readSmaliMethod(root, e04, e04Class, `public static ${name}()Z`);
    assertReturn(method, '0x0', 'Z');
    assert.doesNotMatch(method, /CommonPreference|OooOO0\(\)Z|OooO0o0\(\)I/);
  }
  const config = await readSmaliMethod(root, configFile, 'Lo0Oo00o0/OooO0O0;', 'public static OooO00o()V');
  assert.match(config, /return-void/);
  assert.doesNotMatch(config, /->Oooo0O0\(/);
  for (const name of ['OooO0Oo', 'OooO0o', 'OooO0o0', 'OooO0oo']) {
    assertReturn(await readSmaliMethod(root, e04, e04Class, `public static ${name}()I`), '0x0', 'I');
  }
  assertReturn(await readSmaliMethod(root, e04, e04Class, 'public static OooO0oO()I'), '-0x1', 'I');
  for (const name of ['OooOOO0', 'OooO0oo', 'OooOOOo', 'OooOOOO']) {
    const method = await readSmaliMethod(root, e23, e23Class, `public static final ${name}()Z`);
    assertReturn(method, '0x0', 'Z');
    assert.doesNotMatch(method, /ABItemBean|invoke-interface/);
  }
  const callback = await readSmaliMethod(root, callbackFile, 'Lo0OOOoo/o00oO0o;', 'public static final OooO0OO(Landroid/content/Context;Lo000o0O0/OooO0o;)V');
  assert.equal((callback.match(/invoke-interface \{p1, v0\}, Lo000o0O0\/OooO0o;->OooO00o\(Ljava\/lang\/Object;\)V/g) ?? []).length, 1);
  assert.doesNotMatch(callback, /Lcom\/homework\/abtest\/|Net\.class|OooOOO0\(\)V/);
  const schoolIframe = await readSmaliMethod(root, e23, e23Class, 'public static final OooOO0O(Ljava/lang/String;)Z');
  const baselineIframe = await readSmaliMethod(cacheRoot, e23, e23Class, 'public static final OooOO0O(Ljava/lang/String;)Z');
  assert.equal(schoolIframe, baselineIframe, 'school iframe compatibility method stays unchanged');
}

test('advertising methods return fixed local values and AB completes once without a request', async (t) => {
  await mkdir(fixtureRoot, { recursive: true });
  const tempRoot = await mkdtemp(path.join(fixtureRoot, 'ad-switches-'));
  t.after(() => rm(tempRoot, { recursive: true, force: true }));
  for (const relativePath of [e04, e23, configFile, callbackFile]) {
    const target = path.join(tempRoot, relativePath);
    await mkdir(path.dirname(target), { recursive: true });
    await cp(path.join(cacheRoot, relativePath), target);
  }
  const spec = JSON.parse(await readFile(specPath, 'utf8'));
  const localSpecPath = path.join(tempRoot, 'patch-spec.json');
  await writeFile(localSpecPath, JSON.stringify({
    schemaVersion: 1,
    applicationId: 'io.github.wakeupnoads',
    operations: spec.operations.filter((operation) => operation.id.startsWith('T04-')),
  }));
  await applyPatchSpec({ root: tempRoot, specPath: localSpecPath });
  await assertAdPatches(tempRoot);

  const signedOutput = process.env.SLIM_DECODED_ROOT;
  if (signedOutput) await assertAdPatches(path.resolve(signedOutput));
});
