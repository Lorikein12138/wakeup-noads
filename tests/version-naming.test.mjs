import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createReleaseMetadata, releaseNameFor, assertReleaseMetadataMatches, candidatePaths } from '../scripts/version.mjs';

const digest = '62AFFB92977D5A5B4E78D90D1F7FF36234795A59114327E4E6F169911E671CEA';

test('release naming uses the official baseline and revision', () => {
  assert.equal(releaseNameFor('6.5.2', 1), 'wakeup-noads-v6.5.2-r1');
  assert.equal(releaseNameFor('6.5.2', 2), 'wakeup-noads-v6.5.2-r2');
  assert.throws(() => releaseNameFor('6.5.3', 1), /confirmation/);
  assert.equal(releaseNameFor('6.5.3', 1, { baselineConfirmed: true }), 'wakeup-noads-v6.5.3-r1');
});

test('revision must be a positive integer', () => {
  for (const revision of [0, -1, 1.2, NaN, Infinity, '1']) {
    assert.throws(() => releaseNameFor('6.5.2', revision), /revision/);
  }
});

test('APK filename, versionName, and tagName share one generated name', () => {
  const metadata = createReleaseMetadata({ baselineSha256: digest, baselineVersion: '6.5.2', revision: 1, versionCode: 542 });
  assert.equal(metadata.filename, 'wakeup-noads-v6.5.2-r1.apk');
  assert.equal(metadata.versionName, 'wakeup-noads-v6.5.2-r1');
  assert.equal(metadata.tagName, 'wakeup-noads-v6.5.2-r1');
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 542, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: 'wakeup-noads-v6.5.2-r1',
  }), true);
  assert.throws(() => assertReleaseMetadataMatches({ packageName: 'wrong', versionCode: 542, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), /packageName/);
});

test('each versionCode keeps its own candidate and output folder', () => {
  const first = candidatePaths('tools/_cache/slim-v1-build', 542, 'wakeup-noads-v6.5.2-r1');
  const next = candidatePaths('tools/_cache/slim-v1-build', 543, 'wakeup-noads-v6.5.2-r1');
  assert.notEqual(first.candidateRoot, next.candidateRoot);
  assert.notEqual(first.apkPath, next.apkPath);
  assert.match(first.apkPath, /versionCode-542/);
  assert.match(next.apkPath, /versionCode-543/);
});

test('6.5.4 is a confirmed baseline for release names and metadata', () => {
  const digest654 = '05050A52114FAC52019773F8E7F20C23CBAA23211575E4C378CF274663601623';
  assert.equal(releaseNameFor('6.5.4', 1), 'wakeup-noads-v6.5.4-r1');
  assert.equal(releaseNameFor('6.5.4', 2), 'wakeup-noads-v6.5.4-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest654, baselineVersion: '6.5.4', revision: 2, versionCode: 543 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v6.5.4-r2');
  assert.equal(metadata.baselineSha256, digest654);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 543, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  assert.throws(() => assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 543, versionName: 'wakeup-noads-v6.5.4-r1' }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), /versionName/);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.5.4', '2'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v6.5.4-r2' });
});

test('6.6.0 is a confirmed baseline for release names, metadata, and the CLI', () => {
  const digest660 = '6556E8AC409381BFC686D3407FBE25A2C2603FDC46B4BABFF89620E333712922';
  assert.equal(releaseNameFor('6.6.0', 1), 'wakeup-noads-v6.6.0-r1');
  assert.equal(releaseNameFor('6.6.0', 2), 'wakeup-noads-v6.6.0-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest660, baselineVersion: '6.6.0', revision: 1, versionCode: 550 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v6.6.0-r1');
  assert.equal(metadata.versionCode, 550);
  assert.equal(metadata.baselineSha256, digest660);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 550, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.6.0', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v6.6.0-r1' });
});

test('6.6.2 is a confirmed baseline for release names, metadata, and the CLI', () => {
  const digest662 = '46E43D92FEB4809D6D37643F562DDE4C1524D6B67595A357B3E44571CE7AF36C';
  assert.equal(releaseNameFor('6.6.2', 1), 'wakeup-noads-v6.6.2-r1');
  assert.equal(releaseNameFor('6.6.2', 2), 'wakeup-noads-v6.6.2-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest662, baselineVersion: '6.6.2', revision: 1, versionCode: 552 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v6.6.2-r1');
  assert.equal(metadata.versionCode, 552);
  assert.equal(metadata.baselineSha256, digest662);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 552, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.6.2', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v6.6.2-r1' });
  const unknownCli = spawnSync(process.execPath, ['scripts/version.mjs', '6.6.3', '1'], { encoding: 'utf8' });
  assert.equal(unknownCli.status, 1);
  assert.match(unknownCli.stderr, /a changed official baseline requires explicit confirmation/);
});

test('6.7.0 is a confirmed baseline for release names, metadata, and the CLI', () => {
  const digest670 = '4D099629DF24AEFC996AF0286A47096EECB28946D5567CD8200EC041F72D42E2';
  assert.equal(releaseNameFor('6.7.0', 1), 'wakeup-noads-v6.7.0-r1');
  assert.equal(releaseNameFor('6.7.0', 2), 'wakeup-noads-v6.7.0-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest670, baselineVersion: '6.7.0', revision: 1, versionCode: 560 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v6.7.0-r1');
  assert.equal(metadata.versionCode, 560);
  assert.equal(metadata.baselineSha256, digest670);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 560, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.7.0', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v6.7.0-r1' });
  const unknownCli = spawnSync(process.execPath, ['scripts/version.mjs', '6.7.1', '1'], { encoding: 'utf8' });
  assert.equal(unknownCli.status, 1);
  assert.match(unknownCli.stderr, /a changed official baseline requires explicit confirmation/);
});

test('6.7.2 is a confirmed baseline for release names, metadata, and the CLI', () => {
  const digest672 = '39C9B9A35C19C4C7593EA34A7C5D93E099959DE350D0B433AE273AE1B2DA4F94';
  assert.equal(releaseNameFor('6.7.2', 1), 'wakeup-noads-v6.7.2-r1');
  assert.equal(releaseNameFor('6.7.2', 2), 'wakeup-noads-v6.7.2-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest672, baselineVersion: '6.7.2', revision: 1, versionCode: 562 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v6.7.2-r1');
  assert.equal(metadata.versionCode, 562);
  assert.equal(metadata.baselineSha256, digest672);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 562, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.7.2', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v6.7.2-r1' });
});

test('6.7.4 is a confirmed baseline for release names, metadata, and the CLI', () => {
  const digest674 = '393EB761842BD11FD004CD6E2A909B5E9F0372F45D32B26B7F098D1DFB26C283';
  assert.equal(releaseNameFor('6.7.4', 1), 'wakeup-noads-v6.7.4-r1');
  assert.equal(releaseNameFor('6.7.4', 2), 'wakeup-noads-v6.7.4-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest674, baselineVersion: '6.7.4', revision: 1, versionCode: 563 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v6.7.4-r1');
  assert.equal(metadata.versionCode, 563);
  assert.equal(metadata.baselineSha256, digest674);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 563, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.7.4', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v6.7.4-r1' });
  const unknownCli = spawnSync(process.execPath, ['scripts/version.mjs', '6.7.3', '1'], { encoding: 'utf8' });
  assert.equal(unknownCli.status, 1);
  assert.match(unknownCli.stderr, /a changed official baseline requires explicit confirmation/);
});

test('6.7.6 is a confirmed baseline for release names, metadata, and the CLI', () => {
  const digest676 = 'E9093DB7EFC664141CE30D6EC02666B4449003BD40449A02EF673CD20DB25A00';
  assert.equal(releaseNameFor('6.7.6', 1), 'wakeup-noads-v6.7.6-r1');
  assert.equal(releaseNameFor('6.7.6', 2), 'wakeup-noads-v6.7.6-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest676, baselineVersion: '6.7.6', revision: 1, versionCode: 564 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v6.7.6-r1');
  assert.equal(metadata.versionCode, 564);
  assert.equal(metadata.baselineSha256, digest676);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 564, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.7.6', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v6.7.6-r1' });
});

test('6.8.2 is a confirmed baseline for release names, metadata, and the CLI', () => {
  const digest682 = '980767F5052BF4A61D7DBA12A063BDD55985DF86AD36825F8DFFAE23DBC3F9AD';
  assert.equal(releaseNameFor('6.8.2', 1), 'wakeup-noads-v6.8.2-r1');
  assert.equal(releaseNameFor('6.8.2', 2), 'wakeup-noads-v6.8.2-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest682, baselineVersion: '6.8.2', revision: 1, versionCode: 572 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v6.8.2-r1');
  assert.equal(metadata.versionCode, 572);
  assert.equal(metadata.baselineSha256, digest682);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 572, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.8.2', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v6.8.2-r1' });
});

test('6.9.0 is a confirmed baseline for release names, metadata, and the CLI', () => {
  const digest690 = 'CD5F58441D3AE50EADDF41964A5D0620A658AEAFB0CF46C905E01103E9054FE7';
  assert.equal(releaseNameFor('6.9.0', 1), 'wakeup-noads-v6.9.0-r1');
  assert.equal(releaseNameFor('6.9.0', 2), 'wakeup-noads-v6.9.0-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest690, baselineVersion: '6.9.0', revision: 1, versionCode: 580 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v6.9.0-r1');
  assert.equal(metadata.versionCode, 580);
  assert.equal(metadata.baselineSha256, digest690);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 580, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.9.0', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v6.9.0-r1' });
});

test('6.9.2 is a confirmed baseline for release names, metadata, and the CLI', () => {
  const digest692 = 'F8598D41DB7752822823B287D3F911EF3F5CA19D3CE4BFBDFFFE198446564C7C';
  assert.equal(releaseNameFor('6.9.2', 1), 'wakeup-noads-v6.9.2-r1');
  assert.equal(releaseNameFor('6.9.2', 2), 'wakeup-noads-v6.9.2-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest692, baselineVersion: '6.9.2', revision: 1, versionCode: 582 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v6.9.2-r1');
  assert.equal(metadata.versionCode, 582);
  assert.equal(metadata.baselineSha256, digest692);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 582, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.9.2', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v6.9.2-r1' });
});

test('7.0.0 is a confirmed baseline for release names, metadata, and the CLI', () => {
  const digest700 = '5017C344177AC5DAB3B99A52EB57F0200691F10DB4AAB8DA78F956DA225B5C93';
  assert.equal(releaseNameFor('7.0.0', 1), 'wakeup-noads-v7.0.0-r1');
  assert.equal(releaseNameFor('7.0.0', 2), 'wakeup-noads-v7.0.0-r2');
  const metadata = createReleaseMetadata({ baselineSha256: digest700, baselineVersion: '7.0.0', revision: 1, versionCode: 590 });
  assert.equal(metadata.releaseName, 'wakeup-noads-v7.0.0-r1');
  assert.equal(metadata.versionCode, 590);
  assert.equal(metadata.baselineSha256, digest700);
  assert.equal(assertReleaseMetadataMatches({ packageName: 'io.github.wakeupnoads', versionCode: 590, versionName: metadata.versionName }, {
    ...metadata, packageName: 'io.github.wakeupnoads', releaseName: metadata.releaseName,
  }), true);
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '7.0.0', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 0, cli.stderr);
  assert.deepEqual(JSON.parse(cli.stdout), { releaseName: 'wakeup-noads-v7.0.0-r1' });
});

test('unknown official baselines still require explicit confirmation', () => {
  for (const version of ['6.5.3', '6.5.5', '6.6.1', '6.7.5', '6.8.1', 'wakeup-noads-v6.5.4']) {
    assert.throws(() => releaseNameFor(version, 1), /official dotted numeric version|confirmation/);
  }
  assert.equal(releaseNameFor('6.5.5', 1, { baselineConfirmed: true }), 'wakeup-noads-v6.5.5-r1');
  const cli = spawnSync(process.execPath, ['scripts/version.mjs', '6.6.1', '1'], { encoding: 'utf8' });
  assert.equal(cli.status, 1);
  assert.match(cli.stderr, /a changed official baseline requires explicit confirmation/);
});
