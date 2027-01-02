#!/usr/bin/env node
// Pins the speech models to one version of TinyASR and writes their checksums to ModelFiles.kt.
//
//   node scripts/update-model-files.mjs <GitHub commit> <Hugging Face commit>
//
// Reads every model (about 1.5 GB, nothing is saved) and checks that both mirrors unpack to the same
// file. A model that changed since the last run is offered to people who already have it.
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { createGunzip } from 'node:zlib';

const [github, huggingFace] = process.argv.slice(2);
if (![github, huggingFace].every((c) => /^[0-9a-f]{40}$/.test(c ?? ''))) {
  console.error('Usage: node scripts/update-model-files.mjs <GitHub commit> <Hugging Face commit>');
  process.exit(1);
}

const engine = path.join(
  import.meta.dirname,
  '../modules/tinyasr-native/android/src/main/java/expo/modules/tinyasr/engine'
);
const target = path.join(engine, 'ModelFiles.kt');
const packs = [...readFileSync(path.join(engine, 'ModelCatalogNative.kt'), 'utf8').matchAll(/"([^"]+\.tzf)" to listOf\(/g)];
const files = ['silero_vad.onnx', 'tinypar.tpar', 'tinylid.bin', ...packs.map((m) => m[1])];

/** Downloads are long, so a dropped connection starts that file again instead of ending the run. */
async function retry(task) {
  for (let attempt = 1; ; attempt++) {
    try {
      return await task();
    } catch (error) {
      if (attempt === 5) throw error;
      await new Promise((resolve) => setTimeout(resolve, attempt * 3000));
    }
  }
}

async function fetchOk(url) {
  const response = await fetch(url);
  if (!response.ok) throw new Error(`HTTP ${response.status} for ${url}`);
  return response;
}

/** SHA-256 of the file as downloaded, and unpacked. */
async function hash(url) {
  const packed = createHash('sha256');
  const unpacked = createHash('sha256');
  const response = await fetchOk(url);
  await pipeline(
    Readable.fromWeb(response.body),
    async function* (source) {
      for await (const chunk of source) {
        packed.update(chunk);
        yield chunk;
      }
    },
    createGunzip(),
    async (source) => {
      for await (const chunk of source) unpacked.update(chunk);
    }
  );
  return { packed: packed.digest('hex'), unpacked: unpacked.digest('hex') };
}

const hfRoot = 'https://huggingface.co';
const listing = await retry(async () =>
  (await fetchOk(`${hfRoot}/api/models/TelegramMessenger/TinyASR/tree/${huggingFace}/models`)).json()
);
const hfPacked = new Map(listing.map((entry) => [path.basename(entry.path), entry.lfs?.oid]));

const sums = new Map();
const queue = [...files];
async function worker() {
  for (let file = queue.shift(); file; file = queue.shift()) {
    const gz = `${file}.gz`;
    const main = await retry(() =>
      hash(`https://raw.githubusercontent.com/dkaraush/tinyasr/${github}/models/${gz}`)
    );
    if (main.packed !== hfPacked.get(gz)) {
      const mirror = await retry(() =>
        hash(`${hfRoot}/TelegramMessenger/TinyASR/resolve/${huggingFace}/models/${gz}`)
      );
      if (mirror.unpacked !== main.unpacked) throw new Error(`${file} is not the same on both mirrors`);
    }
    sums.set(file, main.unpacked);
    console.log(`${sums.size}/${files.length} ${file}`);
  }
}
await Promise.all(Array.from({ length: 6 }, worker));

const old = existsSync(target) ? readFileSync(target, 'utf8') : '';
const oldSums = new Map([...old.matchAll(/"([^"]+)" to "([0-9a-f]{64})"/g)].map((m) => [m[1], m[2]]));
const changed = new Set([...(old.match(/CHANGED = setOf<String>\(([^)]*)\)/)?.[1] ?? '').matchAll(/"([^"]+)"/g)].map((m) => m[1]));
for (const file of files) {
  if (oldSums.has(file) && oldSums.get(file) !== sums.get(file)) changed.add(file);
}

writeFileSync(
  target,
  `package expo.modules.tinyasr.engine

/** Written by scripts/update-model-files.mjs. Do not edit by hand. */
internal object ModelFiles {
  /** Fixed versions, so a model only changes together with an app version that was tested with it. */
  const val GITHUB_COMMIT = "${github}"
  const val HUGGING_FACE_COMMIT = "${huggingFace}"

  /** Models that changed since 1.4.3, which did not write down what it downloaded. */
  private val CHANGED = setOf<String>(${[...changed].sort().map((f) => `"${f}"`).join(', ')})

  /** Of the unpacked files: the mirrors pack some of them differently. */
  private val SHA256 = mapOf(
${files.map((f) => `    "${f}" to "${sums.get(f)}"`).join(',\n')}
  )

  fun sha256(fileName: String): String? = SHA256[fileName]

  /** [downloaded]: checksum of the file on the phone, or null when it came from 1.4.3 or earlier. */
  fun isOutdated(fileName: String, downloaded: String?): Boolean {
    val latest = SHA256[fileName] ?: return false
    return if (downloaded == null) fileName in CHANGED else downloaded != latest
  }
}
`
);
console.log(`Wrote ${path.relative(process.cwd(), target)}`);
