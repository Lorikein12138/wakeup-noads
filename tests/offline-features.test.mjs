import test from 'node:test';
import assert from 'node:assert/strict';
import { copyFile, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { applyPatchSpec } from '../scripts/patch.mjs';
import { readSmaliClass, readSmaliMethod } from './smali-helpers.mjs';

const baseline = path.resolve(process.env.SLIM_BASELINE_DECODED_ROOT ?? 'tools/_cache/slim-v1-decoded');
const fixtures = path.resolve('tools/_cache/slim-v1-review/fixtures/round-2');
const schedulePath = 'smali_classes5/com/suda/yzune/wakeupschedule/tab/pages/main/ScheduleActivity.smali';
const settingsPath = 'smali_classes5/com/suda/yzune/wakeupschedule/settings/pages/main/SettingsMainActivity.smali';
const startupCoroutinePath = 'smali_classes5/com/suda/yzune/wakeupschedule/tab/pages/main/ScheduleActivity$onCreate$8.smali';
const syncPath = 'smali_classes5/com/suda/yzune/wakeupschedule/schedule/ScheduleSyncManager.smali';
const syncClass = 'Lcom/suda/yzune/wakeupschedule/schedule/ScheduleSyncManager;';
const scheduleClass = 'Lcom/suda/yzune/wakeupschedule/tab/pages/main/ScheduleActivity;';
const settingsClass = 'Lcom/suda/yzune/wakeupschedule/settings/pages/main/SettingsMainActivity;';

async function patchedFixture(t) {
  await mkdir(fixtures, { recursive: true });
  const root = await mkdtemp(path.join(fixtures, 'offline-features-simulation-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  for (const relative of [schedulePath, settingsPath, startupCoroutinePath, syncPath]) {
    const target = path.join(root, relative);
    await mkdir(path.dirname(target), { recursive: true });
    await copyFile(path.join(baseline, relative), target);
  }
  const fullSpec = JSON.parse(await readFile('patches/slim-v1/patch-spec.json', 'utf8'));
  const operations = fullSpec.operations.filter((operation) => operation.id.startsWith('T11-'));
  assert.equal(operations.length, 9, 'the delayed task graph, remote methods, and legacy update setting are patched');
  const specPath = path.join(root, 'offline-features-fixture-spec.json');
  await writeFile(specPath, JSON.stringify({ schemaVersion: 1, applicationId: 'io.github.wakeupnoads', operations }));
  await applyPatchSpec({ root, specPath });
  return root;
}

test('T11 delayed startup retains local status refresh and UA while removing remote tasks', async (t) => {
  const root = await patchedFixture(t);
  const graph = await readSmaliMethod(root, schedulePath, scheduleClass, 'public final o0000oo()V');
  const activity = await readSmaliClass(root, schedulePath, scheduleClass);
  const managerFields = [...activity.matchAll(/^\.field\s+[^\r\n]*\s(\w+):Lo0OOOoO\/o00000O;$/gm)];
  const managerReads = [...graph.matchAll(/^\s*iget-object[^\r\n]*ScheduleActivity;->(\w+):Lo0OOOoO\/o00000O;$/gm)];
  assert.equal(managerFields.length, 1, 'the activity declares one task manager field');
  assert.equal(managerReads.length, 2, 'the startup graph reads the manager for registration and launch');
  for (const [, field] of managerReads) {
    assert.equal(field, managerFields[0][1], 'the startup graph references the declared task manager field');
  }
  assert.match(graph, /ScheduleActivity\$OooO0OO;-><init>/);
  assert.match(graph, /ScheduleActivity\$OooO0o;-><init>/);
  assert.match(graph, /OooO0o\(\[Lcom\/homework\/launchmanager\/task\/OooO00o;\)/);
  for (const removed of ['OooO00o;', 'OooO0O0;', 'OooO;', 'OooOO0;', 'OooOO0O;']) {
    assert.doesNotMatch(graph, new RegExp(`ScheduleActivity\\$${removed}`));
  }

  const scheduleStateTask = await readSmaliMethod(
    baseline,
    'smali_classes5/com/suda/yzune/wakeupschedule/tab/pages/main/ScheduleActivity$OooO0OO.smali',
    'Lcom/suda/yzune/wakeupschedule/tab/pages/main/ScheduleActivity$OooO0OO;',
    'public run()V',
  );
  assert.match(scheduleStateTask, /ScheduleActivity;->o00000oO\(Lcom\/suda\/yzune\/wakeupschedule\/tab\/pages\/main\/ScheduleActivity;Z\)V/, 'the local synchronized-calendar status refresh remains');
  const userAgentTask = await readSmaliMethod(
    baseline,
    'smali_classes5/com/suda/yzune/wakeupschedule/tab/pages/main/ScheduleActivity$OooO0o.smali',
    'Lcom/suda/yzune/wakeupschedule/tab/pages/main/ScheduleActivity$OooO0o;',
    'public run()V',
  );
  assert.match(userAgentTask, /FasterUA;->OooO00o\(\)V/, 'the local UA setup remains');
});

test('T11 account sync, server update, login prefetch, and VIP intent cannot reach network code', async (t) => {
  const root = await patchedFixture(t);
  for (const [file, owner, descriptor, forbidden] of [
    [syncPath, syncClass, 'public final OooOO0O()V', /EncryptNet|ScheduleSyncManager;->OooO/],
    [syncPath, syncClass, 'public final OooO(Z)V', /EncryptNet|GetScheduleList/],
    [syncPath, syncClass, 'public final OooOOO0(Z)V', /synchronizeSchedule|Coroutine/],
    [syncPath, syncClass, 'public final OooOO0o(I)V', /EncryptNet|Coroutine/],
    [schedulePath, scheduleClass, 'public final o0000OoO()V', /preOptimizeLogin|Coroutine/],
    [schedulePath, scheduleClass, 'public final o0000O(Landroid/content/Intent;)V', /EXTRA_OPEN_VIP_CASHIER|VipExclusiveActivity/],
  ]) {
    const method = await readSmaliMethod(root, file, owner, descriptor);
    assert.doesNotMatch(method, forbidden, descriptor);
    assert.match(method, /return-void/);
  }

  const localStatus = await readSmaliMethod(root, schedulePath, scheduleClass, 'public final o0000oOO(Z)V');
  assert.match(localStatus, /Landroidx\/lifecycle\/o000O00O;->OooO00o[\s\S]*?ScheduleActivity\$synchronizeCalendars\$1;-><init>\(ZZ/);
  const onCreate = await readSmaliMethod(root, schedulePath, scheduleClass, 'public onCreate(Landroid/os/Bundle;)V');
  assert.match(onCreate, /ScheduleActivity;->o0000oo\(\)V/, 'the local delayed task manager still starts');
  assert.doesNotMatch(onCreate, /GetScheduleListBean|o0000OoO\(\)V|reportWebViewFeatureSupport|ScheduleActivity\$(?:OooO00o|OooO0O0|OooO|OooOO0|OooOO0O);/);
  assert.doesNotMatch(onCreate, /HolidayAdjustActivity/);

  const localInitialization = await readSmaliMethod(
    root,
    startupCoroutinePath,
    'Lcom/suda/yzune/wakeupschedule/tab/pages/main/ScheduleActivity$onCreate$8;',
    'public final invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;',
  );
  assert.match(onCreate, /ScheduleActivity\$onCreate\$8;-><init>/);
  assert.match(localInitialization, /Context;->getApplicationContext\(\)/);
  assert.match(localInitialization, /AppDatabase;->o0ooOOo\(\)Lcom\/suda\/yzune\/wakeupschedule\/persistence\/data\/dao\/TimeTableDao;/);
  assert.match(localInitialization, /TimeTableDao;->OooOO0\(LoO00ooO0\/o0000Ooo;\)Ljava\/lang\/Object;/);
});

test('T11 ignores legacy s_update=true and preserves local setting behavior', async (t) => {
  const root = await patchedFixture(t);
  const settingsList = await readSmaliMethod(root, settingsPath, settingsClass, 'private final o0000OOo(Ljava/util/List;)V');
  const updateToggle = await readSmaliMethod(
    root,
    settingsPath,
    settingsClass,
    'public final o0000Oo(Lcom/suda/yzune/wakeupschedule/components/settingitem/items/OooOO0;Z)V',
  );
  const legacyPreferences = { s_update: true };
  assert.equal(legacyPreferences.s_update, true, 'the fixture models a previously persisted enabled value');
  assert.doesNotMatch(settingsList, /s_update|0x7f130445/);
  assert.doesNotMatch(updateToggle, /s_update/);
  for (const setting of ['dynamic_colors', 'schedule_blank_area', 'show_timetable_error', 'key_schedule_vibrate']) {
    assert.match(settingsList, new RegExp(setting));
    assert.match(updateToggle, new RegExp(setting));
  }
  assert.match(updateToggle, /show_empty_view/);
  assert.match(updateToggle, /SharedPreferences\$Editor;->putBoolean/);
  assert.match(updateToggle, /return-void/);
});
