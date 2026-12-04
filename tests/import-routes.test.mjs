import test from 'node:test';
import assert from 'node:assert/strict';
import { copyFile, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { applyPatchSpec } from '../scripts/patch.mjs';
import { readSmaliMethod } from './smali-helpers.mjs';

const baseline = path.resolve(process.env.SLIM_BASELINE_DECODED_ROOT ?? 'tools/_cache/slim-v1-decoded');
const fixtures = path.resolve('tools/_cache/slim-v1-review/fixtures/round-2');
const files = [
  'res/layout/import_schedule_popup_window.xml',
  'smali_classes6/o0Ooooo0.9/o0O0ooO.smali',
  'smali_classes6/com/suda/yzune/wakeupschedule/schedule/pages/main/ScheduleMainFragment.smali',
  'smali_classes6/com/suda/yzune/wakeupschedule/scheduleimport/pages/login/ScheduleImportLoginActivity.smali',
];

async function patchedFixture(t) {
  await mkdir(fixtures, { recursive: true });
  const root = await mkdtemp(path.join(fixtures, 'import-routes-simulation-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  for (const relative of files) {
    const target = path.join(root, relative);
    await mkdir(path.dirname(target), { recursive: true });
    await copyFile(path.join(baseline, relative), target);
  }
  const fullSpec = JSON.parse(await readFile('patches/slim-v1/patch-spec.json', 'utf8'));
  const operations = fullSpec.operations.filter((operation) => operation.id.startsWith('T08-'));
  assert.equal(operations.length, 6, 'layout, menu binding, route guard, and saved-state restore guard operations are present');
  const specPath = path.join(root, 'import-routes-fixture-spec.json');
  await writeFile(specPath, JSON.stringify({ schemaVersion: 1, applicationId: 'io.github.wakeupnoads', operations }));
  await applyPatchSpec({ root, specPath });
  return root;
}

test('import menu retains and binds only the three reviewed rows', async (t) => {
  const root = await patchedFixture(t);
  const xml = await readFile(path.join(root, files[0]), 'utf8');
  const ids = [...xml.matchAll(/android:id="@id\/([^"]+)"/g)].map((match) => match[1]);
  for (const id of ['import_dialog_from_eas', 'import_dialog_from_file', 'import_dialog_from_image']) assert.ok(ids.includes(id), id);
  for (const id of ['import_dialog_from_share_code', 'import_dialog_apply']) {
    const row = xml.split('\n').find((line) => line.includes('android:id="@id/' + id + '"'));
    assert.ok(row?.includes('android:visibility="gone"'), id);
  }
  assert.ok(!ids.includes('import_dialog_from_html') && !ids.includes('import_dialog_from_backup'));
  const binding = await readSmaliMethod(root, files[1], 'Lo0Ooooo0/o0O0ooO;', 'public OooO0o0()V');
  const boundIds = [...binding.matchAll(/^\s*const\s+v\d+,\s*((?:0x7f0903be|0x7f0903bf|0x7f0903c0))\s*$/gm)].map((match) => match[1]);
  assert.deepEqual(boundIds, ['0x7f0903be', '0x7f0903bf', '0x7f0903c0']);
  assert.ok(binding.lastIndexOf('return-void') > binding.lastIndexOf('setOnClickListener('), 'listeners are bound before the method returns');
  assert.equal((binding.match(/setOnClickListener\(Landroid\/view\/View\$OnClickListener;\)V/g) ?? []).length, 3);
});

test('removed share-code and apply IDs return before the import dispatcher', async (t) => {
  const root = await patchedFixture(t);
  const route = await readSmaliMethod(root, files[2], 'Lcom/suda/yzune/wakeupschedule/schedule/pages/main/ScheduleMainFragment;', 'public static final o00OoO0o(Lcom/suda/yzune/wakeupschedule/schedule/pages/main/ScheduleMainFragment;Landroid/content/Context;ZLjava/lang/Integer;)Lkotlin/Unit;');
  const returnDefinition = route.indexOf('\n    :slim_import_removed\n');
  const continueDefinition = route.indexOf('\n    :slim_import_continue\n');
  assert.ok(returnDefinition >= 0 && continueDefinition > returnDefinition);
  const guard = route.slice(route.indexOf('if-eqz p3, :slim_import_continue'), continueDefinition);
  assert.match(guard, /invoke-virtual \{p3\}, Ljava\/lang\/Integer;->intValue\(\)I[\s\S]*?0x7f0903c1[\s\S]*?if-eq v0, v1, :slim_import_removed[\s\S]*?0x7f0903b8[\s\S]*?if-ne v0, v1, :slim_import_continue/);
  assert.match(route.slice(returnDefinition, continueDefinition), /sget-object v0, Lkotlin\/Unit;->INSTANCE:Lkotlin\/Unit;[\s\S]*?return-object v0/);
  const retainedRoutes = route.slice(continueDefinition);
  assert.match(retainedRoutes, /ScheduleImportEntry;->FILE:/);
  assert.match(retainedRoutes, /ScheduleImportEntry;->IMAGE:/);
  assert.match(retainedRoutes, /->createExcelIntent\(/);
  assert.match(retainedRoutes, /0x7f0903be/);
});

test('ScheduleImportLoginActivity saved-state import_type guard is part of the patch set', async () => {
  const spec = JSON.parse(await readFile('patches/slim-v1/patch-spec.json', 'utf8'));
  assert.equal(spec.operations.some((operation) => operation.id.startsWith('T08-E14-')), true);
});

test('code/apply are rejected before Fragment restore for new and saved-state launches', async (t) => {
  const root = await patchedFixture(t);
  const login = await readSmaliMethod(
    root,
    files[3],
    'Lcom/suda/yzune/wakeupschedule/scheduleimport/pages/login/ScheduleImportLoginActivity;',
    'public onCreate(Landroid/os/Bundle;)V',
  );
  const rejectAt = login.indexOf('\n    :slim_v1_import_removed\n');
  const continueAt = login.indexOf('\n    :slim_v1_import_continue\n');
  const guardedPrefix = login.slice(0, rejectAt);
  const rejectBranch = login.slice(rejectAt, continueAt);
  const baselineLogin = await readSmaliMethod(
    baseline,
    files[3],
    'Lcom/suda/yzune/wakeupschedule/scheduleimport/pages/login/ScheduleImportLoginActivity;',
    'public onCreate(Landroid/os/Bundle;)V',
  );
  assert.ok(login.indexOf('getStringExtra(Ljava/lang/String;)Ljava/lang/String;') < rejectAt);
  assert.match(guardedPrefix, /const-string v2, "code"[\s\S]*?String;->equals\(Ljava\/lang\/Object;\)Z[\s\S]*?const-string v2, "apply"/);
  assert.match(rejectBranch, /invoke-super \{p0, v0\}, Lcom\/suda\/yzune\/wakeupschedule\/ui\/base\/BaseActivity;->onCreate\(Landroid\/os\/Bundle;\)V/);
  assert.match(rejectBranch, /Toast;->makeText\(Landroid\/content\/Context;Ljava\/lang\/CharSequence;I\)Landroid\/widget\/Toast;[\s\S]*?Toast;->show\(\)V[\s\S]*?Activity;->finish\(\)V[\s\S]*?return-void/);
  assert.ok(login.indexOf('invoke-super {p0, p1}, Lcom/suda/yzune/wakeupschedule/ui/base/BaseActivity;->onCreate(Landroid/os/Bundle;)V') > continueAt);
  assert.ok(login.indexOf('new-instance p1, Lcom/suda/yzune/wakeupschedule/scheduleimport/pages/code/ScheduleImportCodeFragment;') > continueAt);
  assert.ok(login.indexOf('ScheduleImportFragmentV1$OooO00o;->OooO0O0(') > continueAt);
  assert.ok(login.indexOf('ScheduleImportFragmentV2$OooO00o;->OooO0O0(') > continueAt);
  const continueLabel = '\n    :slim_v1_import_continue\n';
  const localsAt = baselineLogin.search(/^\s*\.locals\s+\d+\s*$/m);
  assert.ok(localsAt >= 0, 'the baseline method declares its locals');
  const baselineInstructions = baselineLogin.slice(baselineLogin.indexOf('\n', localsAt) + 1);
  assert.equal(login.slice(continueAt + continueLabel.length), baselineInstructions, 'all normal import and VIEW file handling remains byte-for-byte after the guard');
});
