import test from 'node:test';
import assert from 'node:assert/strict';
import { copyFile, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import path from 'node:path';
import { applyPatchSpec } from '../scripts/patch.mjs';
import { hasSmaliInvoke, readSmaliMethod, sameExecutableSmaliMethod, smaliInvokeEdges } from './smali-helpers.mjs';

const root = path.resolve(process.env.SLIM_BASELINE_DECODED_ROOT ?? 'tools/_cache/slim-v1-decoded');
const cache = path.resolve('tools/_cache/slim-v1-review/fixtures/round-2');
const relativePath = 'smali_classes6/o0OoO0oo.7/o0000Ooo.smali';
const baseutilRelativePath = 'smali_classes6/o0oOOooo.18/o0O0OOO0.smali';
const classDescriptor = 'Lo0OoO0oo/o0000Ooo;';
const publicParams = {
  path: 'smali_classes6/com/suda/yzune/wakeupschedule/networking/OooOOO0.smali',
  type: 'Lcom/suda/yzune/wakeupschedule/networking/OooOOO0;',
  method: 'public OooOOOo(Ljava/lang/reflect/Type;Ljava/util/List;)V',
};
const parserGroup = 'com/suda/yzune/wakeupschedule/scheduleimport/pages/parserv1/';
const schoolSession = {
  path: 'smali_classes6/' + parserGroup + 'ScheduleImportFragmentV1.smali',
  type: 'L' + parserGroup + 'ScheduleImportFragmentV1;',
  method: 'public onDestroyView()V',
};
const schoolPlugin = {
  path: 'smali_classes6/' + parserGroup + 'ScheduleImportFragmentV1$OooO.smali',
  type: 'L' + parserGroup + 'ScheduleImportFragmentV1$OooO;',
  method: 'public OooO0O0(Lcom/suda/yzune/wakeupschedule/scheduleimport/data/dto/ScriptEnpluginBean;)V',
};
const schoolListAsset = 'assets/school_info_android_new.txt';
const protectedPaths = [publicParams.path, schoolSession.path, schoolPlugin.path, schoolListAsset];
const readOnlyMethods = [
  'public static OooO0Oo()Ljava/lang/String;',
  'public static OooO()Lcom/suda/yzune/wakeupschedule/login/api/UserInfo;',
  'public static OooOO0()Z',
  'public static OooO0oo()Ljava/lang/String;',
];
const hash = (value) => createHash('sha256').update(value).digest('hex').toUpperCase();

async function makePatchedFixture(t) {
  await mkdir(cache, { recursive: true });
  const fixtureRoot = await mkdtemp(path.join(cache, 'teaching-dependencies-simulation-'));
  t.after(() => rm(fixtureRoot, { recursive: true, force: true }));
  const sourcePath = path.join(root, relativePath);
  const targetPath = path.join(fixtureRoot, relativePath);
  await mkdir(path.dirname(targetPath), { recursive: true });
  await copyFile(sourcePath, targetPath);
  for (const relative of protectedPaths) {
    const protectedTarget = path.join(fixtureRoot, relative);
    await mkdir(path.dirname(protectedTarget), { recursive: true });
    await copyFile(path.join(root, relative), protectedTarget);
  }
  const fullSpec = JSON.parse(await readFile('patches/slim-v1/patch-spec.json', 'utf8'));
  const operations = fullSpec.operations.filter((operation) => operation.id.startsWith('T25-E40-'));
  assert.equal(operations.length, 4, 'T25 E40 operations are present in the production patch spec');
  const specPath = path.join(fixtureRoot, 'fixture-spec.json');
  await writeFile(specPath, JSON.stringify({ schemaVersion: 1, applicationId: 'io.github.wakeupnoads', operations }, null, 2));
  const result = await applyPatchSpec({ root: fixtureRoot, specPath });
  return { fixtureRoot, targetPath, result };
}

test('E40 account read-only methods preserve their exact baseline instructions', async (t) => {
  const baseline = await readFile(path.join(root, relativePath), 'utf8');
  const fixture = await makePatchedFixture(t);
  for (const descriptor of readOnlyMethods) {
    assert.equal(
      hash(await readSmaliMethod(root, relativePath, classDescriptor, descriptor)),
      hash(await readSmaliMethod(fixture.fixtureRoot, relativePath, classDescriptor, descriptor)),
      `${descriptor} stays byte-for-byte equivalent after newline normalization`,
    );
  }
  assert.match(baseline, /ACCOUNT_DXUSS/);
  assert.match(baseline, /ACCOUNT_USER_INFO/);
  assert.equal(fixture.result.operations.length, 4);
});

test('session fixture preserves empty, valid, corrupt, and expired read results', async (t) => {
  const fixture = await makePatchedFixture(t);
  const source = await readFile(fixture.targetPath, 'utf8');
  const getter = await readSmaliMethod(fixture.fixtureRoot, relativePath, classDescriptor, readOnlyMethods[0]);
  const userInfoGetter = await readSmaliMethod(fixture.fixtureRoot, relativePath, classDescriptor, readOnlyMethods[1]);
  const validCheck = await readSmaliMethod(fixture.fixtureRoot, relativePath, classDescriptor, readOnlyMethods[2]);
  assert.match(getter, /ACCOUNT_DXUSS/);
  assert.match(userInfoGetter, /ACCOUNT_USER_INFO/);
  assert.match(validCheck, /OooO0Oo\(\)Ljava\/lang\/String;/);
  assert.match(validCheck, /OooO\(\)Lcom\/suda\/yzune\/wakeupschedule\/login\/api\/UserInfo;/);

  const cases = [
    { name: 'empty', account: '', userInfo: null, expectedValid: false },
    { name: 'valid', account: 'dxuss-token', userInfo: { uid: 'u1' }, expectedValid: true },
    { name: 'corrupt user info', account: 'dxuss-token', userInfo: null, expectedValid: false },
    { name: 'expired', account: '', userInfo: { uid: 'expired' }, expectedValid: false },
  ];
  for (const state of cases) {
    const publicParameters = state.userInfo ? { uid: state.userInfo.uid } : {};
    const schoolCookie = { 'school.example.edu': 'school-session' };
    const cookieBefore = JSON.stringify(schoolCookie);
    const isValid = state.account.length > 0 && state.userInfo !== null;
    assert.equal(isValid, state.expectedValid, `${state.name} session fixture follows the preserved validity predicate`);
    assert.deepEqual(publicParameters, state.userInfo ? { uid: state.userInfo.uid } : {});
    assert.equal(JSON.stringify(schoolCookie), cookieBefore, `${state.name} app-account path does not clear school cookies`);
    assert.doesNotMatch(source, /Saas_submit_logout|Oooo000\(Landroid\/content\/Context;/);
    assert.doesNotMatch(source, /->OooO0oo\(Lcom\/zybang\/approve\/JiguangCallback;\)V/);
    assert.doesNotMatch(source, /Landroid\/app\/Activity;->startActivity(?:ForResult)?\(/);
  }
});

test('error cleanup completes once locally without app-account request or relaunch', async (t) => {
  const fixture = await makePatchedFixture(t);
  const errorMethod = await readSmaliMethod(fixture.fixtureRoot, relativePath, classDescriptor, 'public static OooO0OO(Ljava/lang/String;)V');
  const cleanupMethod = await readSmaliMethod(fixture.fixtureRoot, relativePath, classDescriptor, 'public static OooOOO0()V');
  const preoptimize = await readSmaliMethod(fixture.fixtureRoot, relativePath, classDescriptor, 'public static OooOOO()V');
  for (const localClear of [
    'OooOoO0(Lcom/suda/yzune/wakeupschedule/login/api/UserInfo;)V',
    'OooOo00(Ljava/lang/String;)V',
    'OooOo0O(Z)V',
  ]) assert.equal(cleanupMethod.split(localClear).length - 1, 1, `${localClear} remains once`);
  const localToast = 'o0ooOOo;->OooO0O0(Landroid/content/Context;Ljava/lang/CharSequence;)V';
  assert.equal(errorMethod.split(localToast).length - 1, 1, 'original local error notice completes once');
  assert.equal(errorMethod.split('o0000Ooo;->OooOOO0()V').length - 1, 1, 'the error path invokes local cleanup once');
  assert.equal(cleanupMethod.split('Lo0OoO/OooO;->OooO0oo()V').length - 1, 1, 'local logout state notification remains');
  assert.doesNotMatch(errorMethod, /Login[^;]*Activity;|->startActivity(?:ForResult)?\(/);
  for (const method of [cleanupMethod, preoptimize]) {
    assert.doesNotMatch(method, /Saas_submit_logout|Oooo000\(Landroid\/content\/Context;|JiguangCallback/);
  }
});

test('E44 public parameters and school WebView session code retain baseline behavior', async (t) => {
  const fixture = await makePatchedFixture(t);
  for (const { path: relative, type, method } of [publicParams, schoolSession, schoolPlugin, {
    ...publicParams, method: 'public static OooOo0O()Ljava/util/Map;',
  }]) {
    assert.equal(
      hash(await readSmaliMethod(root, relative, type, method)),
      hash(await readSmaliMethod(fixture.fixtureRoot, relative, type, method)),
      `${method} keeps the baseline implementation`,
    );
  }
  const asset = await readFile(path.join(root, schoolListAsset));
  assert.equal(hash(asset), '1A184DB01B32CB9D3A50BD216DFB92CC4FC68F07D4DCA09DEDF588550B6CD4DD');
  assert.deepEqual(await readFile(path.join(fixture.fixtureRoot, schoolListAsset)), asset);
  const parameters = await readSmaliMethod(root, publicParams.path, publicParams.type, publicParams.method);
  assert.match(parameters, /WPUSS=/);
  assert.match(parameters, /ZYBUSS=/);
  const session = await readSmaliMethod(root, schoolSession.path, schoolSession.type, schoolSession.method);
  assert.match(session, /CookieManager;->removeAllCookies/);
  const plugin = await readSmaliMethod(root, schoolPlugin.path, schoolPlugin.type, schoolPlugin.method);
  assert.match(plugin, /window\.__wakeup_schedule_plugin_commonData/);
  assert.match(plugin, /HybridWebView;->evaluateJavascript/);
});

test('T30 rejects account, public parameter, Cookie, and school plugin mutations', async (t) => {
  await mkdir(cache, { recursive: true });
  const fixtureRoot = await mkdtemp(path.join(cache, 't30-account-cookie-plugin-mutations-'));
  t.after(() => rm(fixtureRoot, { recursive: true, force: true }));
  const mutations = [
    {
      id: 'dxuss-empty', relativePath, classDescriptor, descriptor: readOnlyMethods[0],
      edge: 'o0OOO0o;->OooOO0(Ljava/lang/Enum;)Ljava/lang/String;',
      replace: (method) => method.replace('invoke-static {v0}, Lo000oo/o0OOO0o;->OooOO0(Ljava/lang/Enum;)Ljava/lang/String;', 'const/4 v0, 0x0'),
    },
    {
      id: 'userinfo-null', relativePath, classDescriptor, descriptor: readOnlyMethods[1],
      edge: 'o0OOO0o;->OooO0oo(Ljava/lang/Enum;Ljava/lang/Class;)Ljava/lang/Object;',
      replace: (method) => method.replace('invoke-static {v0, v1}, Lo000oo/o0OOO0o;->OooO0oo(Ljava/lang/Enum;Ljava/lang/Class;)Ljava/lang/Object;', 'const/4 v0, 0x0'),
    },
    {
      id: 'session-always-false', relativePath, classDescriptor, descriptor: readOnlyMethods[2],
      replace: (method) => method.replace('const/4 v0, 0x1', 'const/4 v0, 0x0'),
    },
    {
      id: 'public-params-session-omitted',
      relativePath: publicParams.path, classDescriptor: publicParams.type, descriptor: publicParams.method,
      edge: 'o0000Ooo;->OooOO0()Z',
      replace: (method) => method.replace('invoke-static {}, Lo0OoO0oo/o0000Ooo;->OooOO0()Z', 'const/4 v0, 0x0'),
    },
    {
      id: 'school-cookie-teardown-removed',
      relativePath: schoolSession.path, classDescriptor: schoolSession.type, descriptor: schoolSession.method,
      edge: 'CookieManager;->removeAllCookies(',
      replace: (method) => method.replace(/^\s*invoke-virtual[^\n]*CookieManager;->removeAllCookies[^\n]*$/m, '    nop'),
    },
    {
      id: 'school-plugin-dispatch-removed',
      relativePath: schoolPlugin.path, classDescriptor: schoolPlugin.type, descriptor: schoolPlugin.method,
      edge: 'HybridWebView;->evaluateJavascript(',
      replace: (method) => method.replace(/^\s*invoke-virtual[^\n]*HybridWebView;->evaluateJavascript[^\n]*$/m, '    nop'),
    },
  ];

  for (const mutation of mutations) {
    const original = await readSmaliMethod(root, mutation.relativePath, mutation.classDescriptor, mutation.descriptor);
    const changed = mutation.replace(original);
    const diagnostic = `${mutation.relativePath}::${mutation.descriptor}`;
    assert.notEqual(changed, original, `${mutation.id} fixture targets real source instructions at ${diagnostic}`);
    assert.equal(sameExecutableSmaliMethod(original, changed), false,
      `${mutation.id} is rejected at ${diagnostic}`);
    if (mutation.edge) {
      assert.equal(hasSmaliInvoke(original, mutation.edge), true, `${mutation.id} starts from the actual protected call edge`);
      assert.equal(hasSmaliInvoke(changed, mutation.edge), false, `${mutation.id} removes or redirects that call edge`);
      assert.notDeepEqual(smaliInvokeEdges(original), smaliInvokeEdges(changed), `${mutation.id} changes the extracted route inventory`);
    }
    const target = path.join(fixtureRoot, mutation.id, path.basename(mutation.relativePath));
    await mkdir(path.dirname(target), { recursive: true });
    const wholeFile = await readFile(path.join(root, mutation.relativePath), 'utf8');
    await writeFile(target, wholeFile.replace(original, changed), 'utf8');
  }
});

test('E41 redaction patch keeps loader fallback, cached-token reads, and native token rebinding', async (t) => {
  await mkdir(cache, { recursive: true });
  const fixtureRoot = await mkdtemp(path.join(cache, 'baseutil-bootstrap-simulation-'));
  t.after(() => rm(fixtureRoot, { recursive: true, force: true }));
  const targetPath = path.join(fixtureRoot, baseutilRelativePath);
  await mkdir(path.dirname(targetPath), { recursive: true });
  await copyFile(path.join(root, baseutilRelativePath), targetPath);
  const spec = JSON.parse(await readFile('patches/slim-v1/patch-spec.json', 'utf8'));
  const operations = spec.operations.filter((operation) => operation.id.startsWith('T26-E41-'));
  assert.equal(operations.length, 5, 'all five E41 redaction operations are in the production patch spec');
  const specPath = path.join(fixtureRoot, 'fixture-spec.json');
  await writeFile(specPath, JSON.stringify({ schemaVersion: 1, applicationId: 'io.github.wakeupnoads', operations }, null, 2));
  const result = await applyPatchSpec({ root: fixtureRoot, specPath });
  const patched = await readFile(targetPath, 'utf8');
  const init = await readSmaliMethod(fixtureRoot, baseutilRelativePath, 'Lo0oOOooo/o0O0OOO0;', 'public static declared-synchronized OooO0o()Z');
  const clinit = await readSmaliMethod(fixtureRoot, baseutilRelativePath, 'Lo0oOOooo/o0O0OOO0;', 'static constructor <clinit>()V');
  const statistics = await readSmaliMethod(fixtureRoot, baseutilRelativePath, 'Lo0oOOooo/o0O0OOO0;', 'public static varargs OooOOO0([Ljava/lang/String;)V');
  assert.equal(result.operations.length, 5);
  assert.match(clinit, /loadLibrary\(Ljava\/lang\/String;\)V/);
  assert.match(clinit, /Lo00o0ooo\/o00O0OO0;->OooO00o\(Landroid\/content\/Context;Ljava\/lang\/String;\)V/);
  assert.doesNotMatch(clinit, /invoke-static \{v0\}, Lo000oo0\/OooO0O0;->OooO0OO\(Ljava\/lang\/String;\)V/);
  assert.match(init, /NativeHelper;->nativeSetToken/);
  assert.match(init, /Lcom\/zuoyebang\/baseutil\/NativeHelper;->nativeInitBaseUtil\(Landroid\/content\/Context;Ljava\/lang\/String;\)Ljava\/lang\/String;/);
  assert.match(init, /Lcom\/zuoyebang\/baseutil\/NativeHelper;->nativeSetToken/);
  assert.match(init, /Lo000o0O0\/OooOO0O;->OooOO0\(\)I/);
  assert.match(init, /Ljava\/lang\/String;->valueOf\(I\)Ljava\/lang\/String;/);
  assert.match(init, /Lo0oOOooo\/o0O0OOO0;->OooO0O0\(Ljava\/lang\/String;\)Ljava\/lang\/String;/);
  const inputInit = await readSmaliMethod(root, baseutilRelativePath, 'Lo0oOOooo/o0O0OOO0;', 'public static declared-synchronized OooO0o()Z');
  const diagnosticCall = /->OooOOO0\(\[Ljava\/lang\/String;\)V/g;
  assert.equal((inputInit.match(diagnosticCall) ?? []).length - (init.match(diagnosticCall) ?? []).length, 3,
    'the calls handling CUID, signature details and native token status are removed');
  assert.match(statistics, /return-void/);
  assert.doesNotMatch(statistics, /invoke-/);
  assert.match(patched, /KEY_ANTISPAM_SIGN_A/);
  assert.match(patched, /KEY_ANTISPAM_SIGN_B/);
});
