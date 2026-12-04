import test from 'node:test';
import assert from 'node:assert/strict';
import { copyFile, mkdir, mkdtemp, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import path from 'node:path';
import { applyPatchSpec } from '../scripts/patch.mjs';
import { readSmaliMethod } from './smali-helpers.mjs';

const root = path.resolve(process.env.SLIM_BASELINE_DECODED_ROOT ?? 'tools/_cache/slim-v1-decoded');
const cache = path.resolve('tools/_cache/slim-v1-review/fixtures/round-2');
const relativePaths = [
  'res/layout/fragment_excel_import.xml',
  'AndroidManifest.xml',
  'smali_classes6/com/suda/yzune/wakeupschedule/utils/o0OOO0o.smali',
  'smali_classes6/com/suda/yzune/wakeupschedule/scheduleimport/pages/schoollist/ScheduleImportSchoolListActivity.smali',
  'smali_classes6/com/suda/yzune/wakeupschedule/schedule/pages/main/ScheduleMainFragment.smali',
  'smali_classes6/com/suda/yzune/wakeupschedule/scheduleimport/components/ScheduleImportViewModel.smali',
  'smali_classes6/com/suda/yzune/wakeupschedule/scheduleimport/pages/excel/ScheduleImportExcelFragment$importLauncher$1$1.smali',
  'res/layout/layout_permission_privacy.xml',
  'smali_classes6/o0Ooo0O0.3/o0OO00O.smali',
  'smali_classes6/o0Ooo0O0.3/o0OO00O$OooO00o.smali',
];
const hash = (value) => createHash('sha256').update(value.replace(/\r\n/g, '\n')).digest('hex').toUpperCase();

async function makePatchedFixture(t) {
  await mkdir(cache, { recursive: true });
  const fixtureRoot = await mkdtemp(path.join(cache, 'import-privacy-'));
  t.after(() => rm(fixtureRoot, { recursive: true, force: true }));
  for (const relative of relativePaths) {
    const target = path.join(fixtureRoot, relative);
    await mkdir(path.dirname(target), { recursive: true });
    await copyFile(path.join(root, relative), target);
  }
  const spec = JSON.parse(await readFile('patches/slim-v1/patch-spec.json', 'utf8'));
  const operations = spec.operations.filter((operation) => operation.id.startsWith('T12-'));
  assert.equal(operations.length, 11, 'the T12 import controls, help, privacy, adaptation, feedback, and Job operations are present');
  const specPath = path.join(fixtureRoot, 'fixture-spec.json');
  await writeFile(specPath, JSON.stringify({ schemaVersion: 1, applicationId: 'io.github.wakeupnoads', operations }, null, 2));
  const result = await applyPatchSpec({ root: fixtureRoot, specPath });
  return { fixtureRoot, result };
}

test('E27 keeps local import controls and permanently hides online help/template controls', async (t) => {
  const { fixtureRoot, result } = await makePatchedFixture(t);
  assert.equal(result.operations.length, 11);
  const excel = await readFile(path.join(fixtureRoot, relativePaths[0]), 'utf8');
  const manifest = await readFile(path.join(fixtureRoot, relativePaths[1]), 'utf8');
  for (const id of ['tv_template', 'tv_guide']) {
    const element = excel.split(/\r?\n/).find((line) => line.includes(`android:id="@id/${id}"`));
    assert.match(element, /android:visibility="gone"/);
    assert.match(element, /android:clickable="false"/);
  }
  for (const preserved of ['checkbox', 'tv_self']) {
    const control = excel.split(/\r?\n/).find((line) => line.includes('android:id="@id/' + preserved + '"'));
    assert.ok(control, preserved);
    assert.doesNotMatch(control, /android:visibility="gone"|android:clickable="false"/);
  }
  assert.doesNotMatch(manifest, /HtmlImportFragment|\\\.html|wakeup_schedule/);
  assert.match(manifest, /ScheduleImportLoginActivity[\s\S]*?android\.intent\.action\.VIEW[\s\S]*?\.csv/);
});

test('E19 help stays local and search misses no longer offer adaptation', async (t) => {
  const { fixtureRoot } = await makePatchedFixture(t);
  const helper = await readSmaliMethod(
    fixtureRoot,
    relativePaths[2],
    'Lcom/suda/yzune/wakeupschedule/utils/o0OOO0o;',
    'public static OooO0OO(Landroid/content/Context;Ljava/lang/String;)V',
  );
  const helpIndex = helper.indexOf(':slim_removed_online_help');
  const toastIndex = helper.indexOf('在线帮助与宣传入口已移除');
  const returnIndex = helper.indexOf('return-void', toastIndex);
  const nonWebIndex = helper.lastIndexOf(':slim_keep_non_web_open');
  const viewIntentIndex = helper.indexOf('android.intent.action.VIEW');
  assert.ok(helpIndex >= 0 && toastIndex > helpIndex && returnIndex > toastIndex && nonWebIndex > returnIndex);
  assert.ok(viewIntentIndex > nonWebIndex, 'HTTP(S) exits before the legacy browser path');
  assert.equal(helper.split('Context;->startActivity(Landroid/content/Intent;)V').length - 1, 1, 'non-web helper behavior stays in its original branch');
  const routeForScheme = (scheme) => ['http', 'https'].includes(scheme.toLowerCase()) ? 'local-message' : 'original-handler';
  assert.equal(routeForScheme('http'), 'local-message');
  assert.equal(routeForScheme('HTTPS'), 'local-message');
  assert.equal(routeForScheme('content'), 'original-handler');

  const school = await readSmaliMethod(
    fixtureRoot,
    relativePaths[3],
    'Lcom/suda/yzune/wakeupschedule/scheduleimport/pages/schoollist/ScheduleImportSchoolListActivity;',
    'public final o000O0Oo(Ljava/lang/String;)V',
  );
  assert.match(school, /\\u6ca1\\u6709\\u627e\\u5230\\u4f60\\u7684\\u5b66\\u6821\\u54e6/);
  assert.match(school, /Snackbar;->o000oOoO\(\)V/);
  assert.doesNotMatch(school, /\\u7533\\u8bf7\\u9002\\u914d|ScheduleImportSchoolListActivity\$OooO0o;-><init>/);

  assert.match(school, /getLetters\(\)Ljava\/util\/List;/, 'school selection keeps the local letter index');
});

test('E08 bypasses both import-feedback branches, keeps local CSV, and has no retired E15 export upload', async (t) => {
  const { fixtureRoot } = await makePatchedFixture(t);
  const fragment = 'Lcom/suda/yzune/wakeupschedule/schedule/pages/main/ScheduleMainFragment;';
  const successDescriptor = 'public final o00oo0o0(IZ)V';
  const guideDescriptor = 'public final o00o000O()Z';
  for (const descriptor of [successDescriptor, guideDescriptor]) {
    const baseline = await readSmaliMethod(root, relativePaths[4], fragment, descriptor);
    const patched = await readSmaliMethod(fixtureRoot, relativePaths[4], fragment, descriptor);
    assert.match(baseline, /Lo0OOOoo\/o0OOO0o;->OooOOOO\(\)Z/);
    assert.doesNotMatch(patched, /Lo0OOOoo\/o0OOO0o;->OooOOOO\(\)Z/);
    assert.match(patched, /goto :cond_1[\s\S]+\n    :cond_1\n/);
  }
  const success = await readSmaliMethod(fixtureRoot, relativePaths[4], fragment, successDescriptor);
  assert.match(success, /:cond_1[\s\S]+ScheduleMainFragment\$synScheduleWhenImportSuccess\$3;-><init>/);
  const guide = await readSmaliMethod(fixtureRoot, relativePaths[4], fragment, guideDescriptor);
  assert.match(guide, /const\/4 v0, 0x0[\s\S]*\n    :cond_1\n[\s\S]*?return v0/);

  const importRoot = path.join(root, 'smali_classes6/com/suda/yzune/wakeupschedule/scheduleimport');
  for (const entry of await readdir(importRoot, { recursive: true, withFileTypes: true })) {
    if (!entry.isFile() || !entry.name.endsWith('.smali')) continue;
    assert.doesNotMatch(entry.name, /HtmlImportFragment|LoginWebFragment|submitExport/);
    const text = await readFile(path.join(entry.parentPath, entry.name), 'utf8');
    assert.doesNotMatch(text, /\/aiparse\/submit|->submitExport\(/, entry.name);
  }
  const csv = await readFile(path.join(fixtureRoot, relativePaths[6]), 'utf8');
  assert.match(csv, /ScheduleImportViewModel;->OooOooo\(Landroid\/net\/Uri;/);
  assert.equal(csv, await readFile(path.join(root, relativePaths[6]), 'utf8'));
  const viewModel = await readFile(path.join(fixtureRoot, relativePaths[5]), 'utf8');
  assert.equal(viewModel, await readFile(path.join(root, relativePaths[5]), 'utf8'));
});

test('E30 displays the local privacy text plainly and removes every legacy visitor browser path', async (t) => {
  const { fixtureRoot, result } = await makePatchedFixture(t);
  assert.equal(result.operations.length, 11);

  const privacyLayout = await readFile(path.join(fixtureRoot, relativePaths[7]), 'utf8');
  const visitor = privacyLayout.split(/\r?\n/).find((line) => line.includes('android:id="@id/tv_visitor"'));
  assert.ok(visitor, 'the visitor view id remains available to existing bindings');
  assert.match(visitor, /android:visibility="gone"/);
  assert.doesNotMatch(visitor, /android:layout_marginTop=/, 'the hidden view does not leave vertical spacing');

  const privacyPath = relativePaths[8];
  const privacyClass = 'Lo0Ooo0O0/o0OO00O;';
  const listenerSetup = await readSmaliMethod(fixtureRoot, privacyPath, privacyClass, 'public final OooOO0()V');
  assert.equal(listenerSetup.split('setOnClickListener(').length - 1, 4, 'the four consent and settings listeners remain');
  assert.doesNotMatch(listenerSetup, /->o00OOooo:Landroid\/widget\/TextView;/, 'the hidden visitor view receives no listener');

  const plainText = await readSmaliMethod(fixtureRoot, privacyPath, privacyClass, 'public final OooOOOO()V');
  assert.match(plainText, /OooO0o0\(\)Landroid\/text\/Spannable;/, 'the original local policy text is still generated');
  assert.match(plainText, /Ljava\/lang\/Object;->toString\(\)Ljava\/lang\/String;/, 'the spannable is converted to an ordinary String');
  assert.match(plainText, /TextView;->setText\(Ljava\/lang\/CharSequence;\)V/);
  assert.doesNotMatch(plainText, /URLSpan|ClickableSpan|SpannableStringBuilder|setMovementMethod/);

  for (const method of ['public final OooO0o()V']) {
    const disabled = await readSmaliMethod(fixtureRoot, privacyPath, privacyClass, method);
    assert.match(disabled, /return-void/);
    assert.doesNotMatch(disabled, /android\.intent\.action\.VIEW|startActivity/);
  }
  const legacySpanClick = await readSmaliMethod(
    fixtureRoot,
    relativePaths[9],
    'Lo0Ooo0O0/o0OO00O$OooO00o;',
    'public onClick(Landroid/view/View;)V',
  );
  assert.match(legacySpanClick, /return-void/);
  assert.doesNotMatch(legacySpanClick, /android\.intent\.action\.VIEW|startActivity/);

  const agreementAndDenial = await readSmaliMethod(fixtureRoot, privacyPath, privacyClass, 'public onClick(Landroid/view/View;)V');
  const baselineAgreementAndDenial = await readSmaliMethod(root, privacyPath, privacyClass, 'public onClick(Landroid/view/View;)V');
  assert.equal(agreementAndDenial, baselineAgreementAndDenial, 'agreement/denial state transitions, persistence, and callbacks remain byte-for-byte unchanged');
  for (const preserved of [
    'OooOOOO;->OooO0o(Landroid/content/Context;Z)V',
    'o0OO00O;->OooO0oO()V',
    'o0OO00O$OooO0O0;->OooO0O0()V',
    'o0OO00O$OooO0O0;->OooO0OO(ZZ)V',
  ]) assert.ok(agreementAndDenial.includes(preserved), `preserved privacy transition: ${preserved}`);
});
