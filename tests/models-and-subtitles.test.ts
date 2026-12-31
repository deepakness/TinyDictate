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
} from '../src/data/extraModels';
import {
  formatDuration,
  formatEta,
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
  assert.equal(formatEta(-1), 'Estimating…');
  assert.equal(formatEta(0.4), '<1s left');
  assert.equal(formatEta(14.2), '~15s left');
  assert.equal(formatEta(125), '~2m 5s left');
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
