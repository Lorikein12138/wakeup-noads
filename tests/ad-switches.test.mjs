import test from 'node:test';
import assert from 'node:assert/strict';
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { applyPatchSpec } from '../scripts/patch.mjs';
import { readSmaliMethod } from './smali-helpers.mjs';

const cacheRoot = path.resolve('tools/_cache/slim-v1-decoded');
const fixtureRoot = path.resolve('tools/_cache/slim-v1-review/fixtures');
const e04 = 'smali_classes4/o0Ooo0oo.14/o00O0000.smali';
const e23 = 'smali_classes4/o0Ooo0o0.6/o00O0000.smali';
const e04Class = 'Lo0Ooo0oo/o00O0000;';
const e23Class = 'Lo0Ooo0o0/o00O0000;';
const specPath = path.resolve('patches/slim-v1/patch-spec.json');

const configFile = 'smali_classes4/o0o00Oo0.1/OooOOO.smali';
const callbackFile = 'smali_classes4/o0Ooo0o0.6/o000OOo0.smali';

function assertReturn(body, value, resultType) {
  assert.match(body, new RegExp(`const/4 v0, ${value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}`));
  assert.match(body, resultType === 'V' ? /return-void\n\.end method/ : /return v0\n\.end method/);
}

async function assertAdPatches(root) {
  for (const name of ['OooO00o', 'OooO0O0', 'OooO0Oo']) {
    const method = await readSmaliMethod(root, e04, e04Class, `public static ${name}()Z`);
    assertReturn(method, '0x0', 'Z');
    assert.doesNotMatch(method, /CommonPreference|OooOO0\(\)Z|OooO0o0\(\)I/);
  }
  const config = await readSmaliMethod(root, configFile, 'Lo0o00Oo0/OooOOO;', 'public static OooO00o()V');
  assert.match(config, /return-void/);
  assert.doesNotMatch(config, /->Oooo0O0\(/);
  for (const name of ['OooO0o0', 'OooO0o', 'OooO0oO', 'OooO']) {
    assertReturn(await readSmaliMethod(root, e04, e04Class, `public static ${name}()I`), '0x0', 'I');
  }
  assertReturn(await readSmaliMethod(root, e04, e04Class, 'public static OooO0oo()I'), '-0x1', 'I');
  for (const name of ['OooOOO0', 'OooOO0o']) {
    const method = await readSmaliMethod(root, e23, e23Class, `public static final ${name}()Z`);
    assertReturn(method, '0x0', 'Z');
    assert.doesNotMatch(method, /ABItemBean|invoke-interface/);
  }
  const callback = await readSmaliMethod(root, callbackFile, 'Lo0Ooo0o0/o000OOo0;', 'public static final OooO0OO(Landroid/content/Context;Lo00OoOo0/OooOO0O;)V');
  assert.equal((callback.match(/invoke-interface \{p1, v0\}, Lo00OoOo0\/OooOO0O;->OooO00o\(Ljava\/lang\/Object;\)V/g) ?? []).length, 1);
  assert.doesNotMatch(callback, /Lcom\/homework\/abtest\/|Net\.class|OooOOO0\(\)V/);
  const schoolIframe = await readSmaliMethod(root, e23, e23Class, 'public static final OooOO0(Ljava/lang/String;)Z');
  const baselineIframe = await readSmaliMethod(cacheRoot, e23, e23Class, 'public static final OooOO0(Ljava/lang/String;)Z');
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
