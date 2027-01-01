/// <reference types="node" />
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

import {
  ALL_ASR_MODELS,
  EXTRA_MODELS,
  TINYASR_MODEL,
  filterModelsByLanguage,
  findAsrModel,
  modelSupportsLanguage,
  modelUsedForAuto,
} from '../src/data/extraModels';
import { ALL_LANGUAGES } from '../src/data/languages';
import {
  chosenModel,
  engineForLanguage,
  engineLabel,
  isFilesFirst,
  modelsForLanguages,
  qualityOptions,
} from '../src/data/quality';
import {
  fileTitle,
  formatDuration,
  formatEta,
  formatLength,
  formatSpeed,
  formatSegmentsAsSrt,
  formatSegmentsWithTimestamps,
  formatSrtTimestamp,
  joinSegmentsAsText,
} from '../src/data/subtitles';

test('extra Sherpa-ONNX catalog matches SherpaCatalogNative.kt', () => {
  const kotlin = readFileSync(
    'modules/tinyasr-native/android/src/main/java/expo/modules/tinyasr/engine/SherpaCatalogNative.kt',
    'utf8'
  );

  assert.equal(new Set(EXTRA_MODELS.map((m) => m.id)).size, EXTRA_MODELS.length);
  for (const model of EXTRA_MODELS) {
    assert.ok(kotlin.includes(`id = "${model.id}"`), `${model.id} missing in SherpaCatalogNative.kt`);
    assert.ok(
      model.hfRepo && kotlin.includes(`hfRepo = "${model.hfRepo}"`),
      `${model.id} hfRepo mismatch in SherpaCatalogNative.kt`
    );
    assert.ok(model.files && model.files.length >= 2, `${model.id} must declare model files`);
    for (const file of model.files) {
      assert.ok(
        kotlin.includes(`"${file.remoteName}"`),
        `${model.id} file ${file.remoteName} missing in SherpaCatalogNative.kt`
      );
    }
    const summed = model.files.reduce((acc, f) => acc + f.bytes, 0);
    assert.equal(model.totalBytes, summed, `${model.id} totalBytes must equal sum of file sizes`);
  }
});

test('filterModelsByLanguage ranks TinyASR first, then specialized models, then universal fallbacks', () => {
  const ruModels = filterModelsByLanguage('ru');
  assert.equal(ruModels[0].id, TINYASR_MODEL.id);
  const gigaIdx = ruModels.findIndex((m) => m.id === 'gigaam-v3-ru');
  const whisperIdx = ruModels.findIndex((m) => m.id === 'whisper-base');
  assert.ok(gigaIdx > 0, 'Russian filter should include GigaAM v3');
  assert.ok(gigaIdx < whisperIdx, 'Specialized models should rank before universal Whisper');

  const zhModels = filterModelsByLanguage('zh-Hans');
  assert.ok(zhModels.some((m) => m.id === 'sensevoice-small'));
  assert.ok(!zhModels.some((m) => m.id === 'gigaam-v3-ru'));

  assert.equal(filterModelsByLanguage('all').length, ALL_ASR_MODELS.length);
  assert.equal(findAsrModel('parakeet-tdt-v3')?.builtInAutoDetect, true);
  assert.equal(modelSupportsLanguage(findAsrModel('parakeet-tdt-v3')!, 'fr'), true);
  assert.equal(modelSupportsLanguage(findAsrModel('parakeet-tdt-v3')!, 'hi'), false);
});

test('subtitle and telemetry formatters handle edge cases cleanly', () => {
  assert.equal(formatDuration(0), '0:00');
  assert.equal(formatDuration(75), '1:15');
  assert.equal(formatDuration(3661), '1:01:01');
  assert.equal(formatEta(-1), 'Working out the time left…');
  assert.equal(formatEta(0.4), 'Less than a minute left');
  assert.equal(formatEta(60), 'About 1 min left');
  assert.equal(formatEta(125), 'About 3 min left');
  assert.equal(formatEta(3700), 'About 1 h 2 min left');
  assert.equal(formatSpeed(0), '');
  assert.equal(formatSpeed(Infinity), '');
  assert.equal(formatSpeed(0.3), '1 word per second');
  assert.equal(formatSpeed(47.6), '48 words per second');
  assert.equal(formatLength(0.2), '1 sec');
  assert.equal(formatLength(59.7), '1 min');
  assert.equal(formatLength(2880), '48 min');
  assert.equal(formatLength(4320), '1 h 12 min');
  assert.equal(formatLength(7200), '2 h');
  assert.equal(fileTitle('Interview.with.Asha.m4a'), 'Interview.with.Asha');
  assert.equal(fileTitle('Voice note 2.0 final'), 'Voice note 2.0 final');
  assert.equal(fileTitle('.mp3'), '.mp3');
  assert.equal(formatSrtTimestamp(65.432), '00:01:05,432');

  const segments = [
    { start: 0.5, end: 3.25, text: 'Hello world.', language: 'en' },
    { start: 4.0, end: 4.0, text: 'Second line.', language: 'en' },
  ];
  assert.equal(
    formatSegmentsAsSrt(segments),
    '1\n00:00:00,500 --> 00:00:03,250\nHello world.\n\n2\n00:00:04,000 --> 00:00:04,200\nSecond line.'
  );
  assert.equal(
    formatSegmentsWithTimestamps(segments),
    '[0:00] Hello world.\n[0:04] Second line.'
  );
  assert.equal(joinSegmentsAsText(segments), 'Hello world. Second line.');
});

test('Whisper is only offered for languages it knows, as in SherpaCatalogNative.kt', () => {
  const kotlin = readFileSync(
    'modules/tinyasr-native/android/src/main/java/expo/modules/tinyasr/engine/SherpaCatalogNative.kt',
    'utf8'
  );
  const table = kotlin.match(/WHISPER_V2_LANGUAGES: Set<String> = setOf\(([^)]*)\)/)![1];
  const known = new Set([...table.matchAll(/"([^"]+)"/g)].map((m) => m[1]));
  for (const language of ALL_LANGUAGES) {
    const base = language.code.toLowerCase().split(/[-_]/)[0];
    for (const id of ['whisper-base', 'whisper-small', 'whisper-turbo']) {
      assert.equal(
        modelSupportsLanguage(findAsrModel(id)!, language.code),
        known.has(base) || (id === 'whisper-turbo' && base === 'yue'),
        `${id} ${language.code}`
      );
    }
  }
});

test('Auto-detect only uses a model that can tell all the languages apart', () => {
  const uses = (id: string, codes: string[]) => modelUsedForAuto(findAsrModel(id)!, codes);
  assert.equal(uses('tinyasr', ['en', 'or']), true);
  assert.equal(uses('moonshine-base-en', ['en']), true);
  assert.equal(uses('moonshine-base-en', ['en', 'hi']), false);
  assert.equal(uses('sensevoice-small', ['en', 'hi']), false);
  assert.equal(uses('sensevoice-small', ['en', 'ja']), true);
  assert.equal(uses('canary-180m-flash', ['en', 'fr']), false);
  assert.equal(uses('whisper-small', ['en', 'hi']), true);
  assert.equal(uses('whisper-small', ['en', 'or']), false);
});

test('quality options fit the language and work with Auto-detect where possible', () => {
  const ids = (code: string, all: string[]) => {
    const { more, most } = qualityOptions(code, all);
    return [more?.id, most?.id];
  };
  assert.deepEqual(ids('en', ['en']), ['moonshine-base-en', 'parakeet-tdt-v3']);
  assert.deepEqual(ids('en', ['en', 'hi']), ['whisper-small', 'whisper-turbo']);
  assert.deepEqual(ids('hi', ['en', 'hi']), ['whisper-small', 'whisper-turbo']);
  assert.deepEqual(ids('ja', ['ja', 'en']), ['sensevoice-small', 'whisper-turbo']);
  assert.deepEqual(ids('or', ['or']), [undefined, undefined]);
  for (const { code } of ALL_LANGUAGES) {
    const { more, most, others } = qualityOptions(code, [code]);
    const all = [more, most, ...others].filter(Boolean);
    assert.equal(new Set(all).size, all.length);
    assert.equal(all.length, filterModelsByLanguage(code).length - 1, code);
  }
});

test('a language falls back to Fast when the chosen model cannot be used for it', () => {
  assert.equal(engineForLanguage('hi', 'whisper-small', ['whisper-small']).id, 'whisper-small');
  assert.equal(engineForLanguage('hi', 'whisper-small', []).id, 'tinyasr');
  assert.equal(engineForLanguage('hi', 'moonshine-base-en', ['moonshine-base-en']).id, 'tinyasr');
  assert.equal(engineLabel('tinyasr'), 'Fast');
  assert.equal(engineLabel('whisper-small'), 'Whisper Small');
});

test('the Speech models screen lists every model once', () => {
  const all = EXTRA_MODELS.map((m) => m.id).sort();
  const ids = (models: { id: string }[]) => models.map((m) => m.id);
  for (const codes of [[], ['hi'], ['en', 'hi'], ['or'], ALL_LANGUAGES.map((l) => l.code)]) {
    const { usable, other } = modelsForLanguages(codes);
    assert.deepEqual([...ids(usable), ...ids(other)].sort(), all, codes.join());
    for (const model of usable) assert.ok(codes.some((c) => modelSupportsLanguage(model, c)));
    for (const model of other) assert.ok(!codes.some((c) => modelSupportsLanguage(model, c)));
  }
  assert.deepEqual(ids(modelsForLanguages(['en', 'hi']).usable).slice(0, 2), [
    'whisper-small',
    'whisper-turbo',
  ]);
  // A model that is on the phone stays in reach even when no language uses it.
  assert.ok(ids(modelsForLanguages(['hi'], ['gigaam-v3-ru']).usable).includes('gigaam-v3-ru'));
  assert.equal(modelsForLanguages([]).usable.length, 0);
});

test('the chosen model is TinyASR when nothing else is on the phone', () => {
  assert.equal(chosenModel('tinyasr', []).id, 'tinyasr');
  assert.equal(chosenModel('whisper-small', []).id, 'tinyasr');
  assert.equal(chosenModel('whisper-small', ['whisper-small']).id, 'whisper-small');
  assert.equal(isFilesFirst(findAsrModel('whisper-turbo')!), true);
  assert.equal(isFilesFirst(findAsrModel('whisper-small')!), false);
});
