import assert from 'node:assert/strict';
import { test } from 'node:test';

import { availableUpdates, findLanguage, notYetChosen, resolveUserLanguages, upgradeLanguages, ALL_LANGUAGES } from '../src/data/languages';
import { isNewerVersion } from '../src/data/updates';

const pick = (...keys: string[]) => keys.map((key) => findLanguage(key)!);
const files = (items: { file: string }[]) => items.map((i) => i.file);

test('versions compare by number, not by letter', () => {
  assert.ok(isNewerVersion('v1.10.0', '1.9.3'));
  assert.ok(isNewerVersion('1.5.0', '1.4.3'));
  assert.ok(!isNewerVersion('1.4.3', '1.4.3'));
  assert.ok(!isNewerVersion('v1.4.3', '1.5.0'));
});

test('English is listed once, in its best model, and the old one still resolves', () => {
  assert.deepEqual(ALL_LANGUAGES.filter((l) => l.code === 'en').map((l) => l.key), ['en.tzf:en']);
  assert.equal(findLanguage('en-ru-uk.tzf:en')?.replacedBy, 'en.tzf:en');
  const chosen = pick('en-ru-uk.tzf:en');
  assert.ok(!notYetChosen(ALL_LANGUAGES, chosen).some((l) => l.code === 'en'));
});

test('people with the old English are offered the new one until they have it', () => {
  const chosen = pick('hi-mr-ur.tzf:hi', 'en-ru-uk.tzf:en', 'en-ru-uk.tzf:ru');
  const installed = ['hi-mr-ur.tzf', 'en-ru-uk.tzf'];
  assert.deepEqual(files(availableUpdates(chosen, installed, [])), ['en.tzf']);
  assert.deepEqual(files(availableUpdates(chosen, [...installed, 'en.tzf'], [])), []);
  // Hindi and Russian stay where they are.
  assert.deepEqual(upgradeLanguages(chosen).map((l) => l.key), ['hi-mr-ur.tzf:hi', 'en.tzf:en', 'en-ru-uk.tzf:ru']);
});

test('nothing is offered to people who do not use English, or already have the new model', () => {
  assert.deepEqual(availableUpdates(pick('en-ru-uk.tzf:ru'), ['en-ru-uk.tzf'], []), []);
  assert.deepEqual(availableUpdates(pick('en.tzf:en'), ['en.tzf'], []), []);
});

test('a new version of a model is offered, unless that model is about to be replaced', () => {
  const chosen = pick('en-ru-uk.tzf:en', 'hi-mr-ur.tzf:hi');
  const installed = ['en-ru-uk.tzf', 'hi-mr-ur.tzf', 'tinylid.bin'];
  assert.deepEqual(files(availableUpdates(chosen, installed, installed)), ['en.tzf', 'tinylid.bin', 'hi-mr-ur.tzf']);
});

test('English does not show up twice while both models are there', () => {
  const both = ['en.tzf', 'en-ru-uk.tzf'];
  assert.deepEqual(resolveUserLanguages(both, ['en-ru-uk.tzf:en']).map((l) => l.key), ['en-ru-uk.tzf:en']);
  assert.deepEqual(resolveUserLanguages(both, []).map((l) => l.key), ['en.tzf:en']);
});
