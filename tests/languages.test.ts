/// <reference types="node" />
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

import {
  ALL_LANGUAGES,
  POPULAR_LANGUAGES,
  findLanguage,
  missingDownloads,
  resolveUserLanguages,
  searchLanguages,
  suggestLanguages,
  writtenLanguageLabel,
} from '../src/data/languages';
import { CORE_ASSETS, MODEL_PACKS, formatBytes } from '../src/data/modelCatalog';

const CORE_FILES = CORE_ASSETS.map((a) => a.file);

test('catalog entries are well formed and unique', () => {
  assert.equal(CORE_ASSETS.length, 3);
  assert.ok(MODEL_PACKS.length >= 37);
  assert.equal(new Set(MODEL_PACKS.map((p) => p.file)).size, MODEL_PACKS.length);
  assert.equal(new Set(ALL_LANGUAGES.map((l) => l.key)).size, ALL_LANGUAGES.length);
  for (const pack of MODEL_PACKS) {
    assert.ok(pack.file.endsWith('.tzf'));
    assert.ok(pack.compressedBytes > 25_000_000);
  }
  assert.ok(POPULAR_LANGUAGES.every(Boolean));
});

test('the Kotlin catalog lists the same languages as the TypeScript one', () => {
  const kotlin = readFileSync(
    'modules/tinyasr-native/android/src/main/java/expo/modules/tinyasr/engine/ModelCatalogNative.kt',
    'utf8'
  );
  for (const pack of MODEL_PACKS) {
    const line = kotlin.split('\n').find((l) => l.includes(`"${pack.file}" to listOf(`));
    assert.ok(line, `${pack.file} is missing from ModelCatalogNative.kt`);
    const native = [...line.matchAll(/"([^"]+)" to "([^"]+)"/g)].map((m) => `${m[1]}=${m[2]}`);
    assert.deepEqual(native, pack.languages.map((l) => `${l.code}=${l.label}`), pack.file);
  }
});

test('every model has a checksum', () => {
  const kotlin = readFileSync(
    'modules/tinyasr-native/android/src/main/java/expo/modules/tinyasr/engine/ModelFiles.kt',
    'utf8'
  );
  for (const { file } of [...CORE_ASSETS, ...MODEL_PACKS]) {
    assert.match(kotlin, new RegExp(`"${file.replaceAll('.', '\\.')}" to "[0-9a-f]{64}"`), file);
  }
});

test('search matches English names, native names and exact codes', () => {
  assert.equal(searchLanguages('hindi')[0].code, 'hi');
  assert.equal(searchLanguages('हिन्दी')[0].code, 'hi');
  assert.equal(searchLanguages('ta')[0].code, 'ta');
  assert.equal(searchLanguages('zzz').length, 0);
  assert.equal(searchLanguages('  ').length, ALL_LANGUAGES.length);
});

test('suggestions follow the device languages', () => {
  assert.deepEqual(suggestLanguages(['hi-IN', 'en-IN']), ['hi-mr-ur.tzf:hi', 'en.tzf:en']);
  assert.deepEqual(suggestLanguages(['zh-Hant-TW']), ['zh.tzf:zh-Hant']);
  assert.deepEqual(suggestLanguages(['zh-CN']), ['zh.tzf:zh-Hans']);
  assert.equal(findLanguage(suggestLanguages(['nb-NO'])[0])?.code, 'no-Bokmål');
  assert.deepEqual(suggestLanguages(['xx-YY']), ['en.tzf:en']);
  assert.deepEqual(suggestLanguages([]), ['en.tzf:en']);
});

test('user languages fall back to the first language of an unclaimed pack', () => {
  const codes = (installed: string[], preferred: string[]) =>
    resolveUserLanguages(installed, preferred).map((l) => l.code);
  assert.deepEqual(codes(['en-ru-uk.tzf', 'hi-mr-ur.tzf'], []), ['en', 'hi']);
  assert.deepEqual(codes(['hi-mr-ur.tzf'], ['hi-mr-ur.tzf:mr']), ['mr']);
  // Chosen but not downloaded yet: listed, so the UI can show progress.
  assert.deepEqual(codes(['en-ru-uk.tzf'], ['en-ru-uk.tzf:en', 'fr-de.tzf:fr']), ['en', 'fr']);
});

test('downloads are shared between languages and skip what is installed', () => {
  assert.deepEqual(
    missingDownloads(['hi-mr-ur.tzf:hi', 'hi-mr-ur.tzf:mr'], []).map((i) => i.file),
    [...CORE_FILES, 'hi-mr-ur.tzf']
  );
  assert.deepEqual(
    missingDownloads(['hi-mr-ur.tzf:mr'], [...CORE_FILES, 'hi-mr-ur.tzf']),
    []
  );
});

test('sizes are short and readable', () => {
  assert.equal(formatBytes(0), '0 B');
  assert.equal(formatBytes(714826), '698 KB');
  assert.equal(formatBytes(3877996), '3.7 MB');
  assert.equal(formatBytes(33400935), '32 MB');
});

test('Hindi is found as Hinglish and is called that when it is written that way', () => {
  assert.equal(searchLanguages('hinglish')[0].code, 'hi');
  assert.equal(writtenLanguageLabel('hi', true), 'Hinglish');
  assert.equal(writtenLanguageLabel('hi', false), 'Hindi');
  assert.equal(writtenLanguageLabel('mr', true), 'Marathi');
});
