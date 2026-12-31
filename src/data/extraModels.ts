export type ModelSpeedTier = 'Instant' | 'Fast' | 'Moderate';
export type ModelAccuracyTier = 'Standard' | 'High' | 'Best';
export type ModelStreamingMode = 'Live streaming' | 'On pause';

export interface ExtraModelFile {
  remoteName: string;
  localName: string;
  bytes: number;
}

export interface AsrModelOption {
  id: string;
  name: string;
  provider: string;
  /** 'tinyasr' uses modular .tzf packs; 'sherpa' downloads from Hugging Face into sherpa_models/<id> */
  backend: 'tinyasr' | 'sherpa';
  /** Language codes supported, or ['*'] for ~99 languages. */
  languages: string[];
  languageSummary: string;
  speed: ModelSpeedTier;
  accuracy: ModelAccuracyTier;
  mode: ModelStreamingMode;
  builtInAutoDetect: boolean;
  recommendedMinRamGb: number;
  totalBytes: number;
  summary: string;
  bestFor: 'keyboard' | 'both' | 'files';
  hfRepo?: string;
  files?: ExtraModelFile[];
}

export const TINYASR_MODEL: AsrModelOption = {
  id: 'tinyasr',
  name: 'TinyASR (Default)',
  provider: 'Telegram',
  backend: 'tinyasr',
  languages: ['*'],
  languageSummary: '75 languages (35 MB/pack)',
  speed: 'Instant',
  accuracy: 'High',
  mode: 'Live streaming',
  builtInAutoDetect: false,
  recommendedMinRamGb: 2,
  totalBytes: 35_000_000,
  summary: 'Ultra-lightweight live streaming with built-in punctuation and paragraphs. Best default for every phone.',
  bestFor: 'both',
};

/**
 * Curated Sherpa-ONNX models. Must stay in sync with `SherpaCatalogNative.kt`
 * (verified automatically by `tests/languages.test.ts`).
 */
export const EXTRA_MODELS: AsrModelOption[] = [
  {
    id: 'moonshine-tiny-en',
    name: 'Moonshine v2 Tiny (English)',
    provider: 'Useful Sensors',
    backend: 'sherpa',
    languages: ['en'],
    languageSummary: 'English only',
    speed: 'Instant',
    accuracy: 'High',
    mode: 'On pause',
    builtInAutoDetect: false,
    recommendedMinRamGb: 3,
    totalBytes: 13_281_600 + 30_412_256 + 549_350,
    summary: 'Compact edge model tuned specifically for fast, low-memory English speech.',
    bestFor: 'both',
    hfRepo: 'csukuangfj2/sherpa-onnx-moonshine-tiny-en-quantized-2026-02-27',
    files: [
      { remoteName: 'encoder_model.ort', localName: 'encoder_model.ort', bytes: 13_281_600 },
      { remoteName: 'decoder_model_merged.ort', localName: 'decoder_model_merged.ort', bytes: 30_412_256 },
      { remoteName: 'tokens.txt', localName: 'tokens.txt', bytes: 549_350 },
    ],
  },
  {
    id: 'moonshine-base-en',
    name: 'Moonshine v2 Base (English)',
    provider: 'Useful Sensors',
    backend: 'sherpa',
    languages: ['en'],
    languageSummary: 'English only',
    speed: 'Fast',
    accuracy: 'Best',
    mode: 'On pause',
    builtInAutoDetect: false,
    recommendedMinRamGb: 4,
    totalBytes: 31_326_816 + 109_424_400 + 549_350,
    summary: 'Higher-accuracy English edge model with strong punctuation and crisp phrasing.',
    bestFor: 'both',
    hfRepo: 'csukuangfj2/sherpa-onnx-moonshine-base-en-quantized-2026-02-27',
    files: [
      { remoteName: 'encoder_model.ort', localName: 'encoder_model.ort', bytes: 31_326_816 },
      { remoteName: 'decoder_model_merged.ort', localName: 'decoder_model_merged.ort', bytes: 109_424_400 },
      { remoteName: 'tokens.txt', localName: 'tokens.txt', bytes: 549_350 },
    ],
  },
  {
    id: 'moonshine-base-es',
    name: 'Moonshine v2 Base (Spanish)',
    provider: 'Useful Sensors',
    backend: 'sherpa',
    languages: ['es'],
    languageSummary: 'Spanish only',
    speed: 'Fast',
    accuracy: 'Best',
    mode: 'On pause',
    builtInAutoDetect: false,
    recommendedMinRamGb: 4,
    totalBytes: 20_964_320 + 43_612_200 + 532_090,
    summary: 'Dedicated compact Spanish model with very low word error rate (~4.9% WER).',
    bestFor: 'both',
    hfRepo: 'csukuangfj2/sherpa-onnx-moonshine-base-es-quantized-2026-02-27',
    files: [
      { remoteName: 'encoder_model.ort', localName: 'encoder_model.ort', bytes: 20_964_320 },
      { remoteName: 'decoder_model_merged.ort', localName: 'decoder_model_merged.ort', bytes: 43_612_200 },
      { remoteName: 'tokens.txt', localName: 'tokens.txt', bytes: 532_090 },
    ],
  },
  {
    id: 'moonshine-base-ar',
    name: 'Moonshine v2 Base (Arabic)',
    provider: 'Useful Sensors',
    backend: 'sherpa',
    languages: ['ar'],
    languageSummary: 'Arabic only',
    speed: 'Fast',
    accuracy: 'High',
    mode: 'On pause',
    builtInAutoDetect: false,
    recommendedMinRamGb: 4,
    totalBytes: 31_326_824 + 109_424_552 + 549_350,
    summary: 'Dedicated Arabic speech model built for fast on-device CPU decoding.',
    bestFor: 'both',
    hfRepo: 'csukuangfj2/sherpa-onnx-moonshine-base-ar-quantized-2026-02-27',
    files: [
      { remoteName: 'encoder_model.ort', localName: 'encoder_model.ort', bytes: 31_326_824 },
      { remoteName: 'decoder_model_merged.ort', localName: 'decoder_model_merged.ort', bytes: 109_424_552 },
      { remoteName: 'tokens.txt', localName: 'tokens.txt', bytes: 549_350 },
    ],
  },
  {
    id: 'sensevoice-small',
    name: 'SenseVoice Small (CJK + EN)',
    provider: 'Alibaba FunASR',
    backend: 'sherpa',
    languages: ['zh-Hans', 'zh-Hant', 'yue', 'en', 'ja', 'ko'],
    languageSummary: 'Chinese, Cantonese, English, Japanese, Korean',
    speed: 'Instant',
    accuracy: 'Best',
    mode: 'On pause',
    builtInAutoDetect: true,
    recommendedMinRamGb: 4,
    totalBytes: 237_115_547 + 315_894,
    summary: 'Top-tier East Asian + English model with built-in auto-detect and mid-sentence code-switching.',
    bestFor: 'both',
    hfRepo: 'csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09',
    files: [
      { remoteName: 'model.int8.onnx', localName: 'model.int8.onnx', bytes: 237_115_547 },
      { remoteName: 'tokens.txt', localName: 'tokens.txt', bytes: 315_894 },
    ],
  },
  {
    id: 'canary-180m-flash',
    name: 'NVIDIA Canary 180M Flash',
    provider: 'NVIDIA NeMo',
    backend: 'sherpa',
    languages: ['en', 'es', 'de', 'fr'],
    languageSummary: 'English, Spanish, German, French',
    speed: 'Fast',
    accuracy: 'Best',
    mode: 'On pause',
    builtInAutoDetect: false,
    recommendedMinRamGb: 4,
    totalBytes: 132_678_643 + 74_437_848 + 53_555,
    summary: 'Compact high-accuracy NVIDIA model for Western European languages with punctuation.',
    bestFor: 'both',
    hfRepo: 'csukuangfj/sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8',
    files: [
      { remoteName: 'encoder.int8.onnx', localName: 'encoder.int8.onnx', bytes: 132_678_643 },
      { remoteName: 'decoder.int8.onnx', localName: 'decoder.int8.onnx', bytes: 74_437_848 },
      { remoteName: 'tokens.txt', localName: 'tokens.txt', bytes: 53_555 },
    ],
  },
  {
    id: 'gigaam-v3-ru',
    name: 'GigaAM v3 Punct (Russian)',
    provider: 'SaluteDevices',
    backend: 'sherpa',
    languages: ['ru'],
    languageSummary: 'Russian only',
    speed: 'Fast',
    accuracy: 'Best',
    mode: 'On pause',
    builtInAutoDetect: false,
    recommendedMinRamGb: 4,
    totalBytes: 224_570_820 + 4_600_132 + 2_712_896 + 13_354,
    summary: 'State-of-the-art Russian speech recognition with native punctuation and capitalization.',
    bestFor: 'both',
    hfRepo: 'csukuangfj/sherpa-onnx-nemo-transducer-punct-giga-am-v3-russian-2025-12-16',
    files: [
      { remoteName: 'encoder.int8.onnx', localName: 'encoder.int8.onnx', bytes: 224_570_820 },
      { remoteName: 'decoder.onnx', localName: 'decoder.onnx', bytes: 4_600_132 },
      { remoteName: 'joiner.onnx', localName: 'joiner.onnx', bytes: 2_712_896 },
      { remoteName: 'tokens.txt', localName: 'tokens.txt', bytes: 13_354 },
    ],
  },
  {
    id: 'parakeet-tdt-v3',
    name: 'NVIDIA Parakeet TDT 0.6B v3',
    provider: 'NVIDIA NeMo',
    backend: 'sherpa',
    languages: [
      'bg', 'hr', 'cs', 'da', 'nl', 'en', 'et', 'fi', 'fr', 'de', 'el', 'hu', 'it',
      'lv', 'lt', 'mt', 'pl', 'pt', 'ro', 'sk', 'sl', 'es', 'sv', 'ru', 'uk',
    ],
    languageSummary: '25 European languages (auto-detect built-in)',
    speed: 'Fast',
    accuracy: 'Best',
    mode: 'On pause',
    builtInAutoDetect: true,
    recommendedMinRamGb: 8,
    totalBytes: 653_312_901 + 11_845_274 + 6_355_277 + 93_939,
    summary: 'Flagship accuracy across 25 European languages with native auto-detect. Best on 8 GB+ phones and audio files.',
    bestFor: 'files',
    hfRepo: 'csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8',
    files: [
      { remoteName: 'encoder.int8.onnx', localName: 'encoder.int8.onnx', bytes: 653_312_901 },
      { remoteName: 'decoder.int8.onnx', localName: 'decoder.int8.onnx', bytes: 11_845_274 },
      { remoteName: 'joiner.int8.onnx', localName: 'joiner.int8.onnx', bytes: 6_355_277 },
      { remoteName: 'tokens.txt', localName: 'tokens.txt', bytes: 93_939 },
    ],
  },
  {
    id: 'whisper-base',
    name: 'Whisper Base (Multilingual)',
    provider: 'OpenAI',
    backend: 'sherpa',
    languages: ['*'],
    languageSummary: '99 languages (auto-detect built-in)',
    speed: 'Fast',
    accuracy: 'Standard',
    mode: 'On pause',
    builtInAutoDetect: true,
    recommendedMinRamGb: 4,
    totalBytes: 29_120_534 + 130_672_026 + 816_730,
    summary: 'Lightweight universal fallback covering ~99 languages with built-in language detection.',
    bestFor: 'both',
    hfRepo: 'csukuangfj/sherpa-onnx-whisper-base',
    files: [
      { remoteName: 'base-encoder.int8.onnx', localName: 'base-encoder.int8.onnx', bytes: 29_120_534 },
      { remoteName: 'base-decoder.int8.onnx', localName: 'base-decoder.int8.onnx', bytes: 130_672_026 },
      { remoteName: 'base-tokens.txt', localName: 'base-tokens.txt', bytes: 816_730 },
    ],
  },
  {
    id: 'whisper-small',
    name: 'Whisper Small (Multilingual)',
    provider: 'OpenAI',
    backend: 'sherpa',
    languages: ['*'],
    languageSummary: '99 languages (auto-detect built-in)',
    speed: 'Moderate',
    accuracy: 'High',
    mode: 'On pause',
    builtInAutoDetect: true,
    recommendedMinRamGb: 6,
    totalBytes: 112_442_483 + 262_226_114 + 816_730,
    summary: 'Strong multilingual accuracy for accents and long audio recordings.',
    bestFor: 'files',
    hfRepo: 'csukuangfj/sherpa-onnx-whisper-small',
    files: [
      { remoteName: 'small-encoder.int8.onnx', localName: 'small-encoder.int8.onnx', bytes: 112_442_483 },
      { remoteName: 'small-decoder.int8.onnx', localName: 'small-decoder.int8.onnx', bytes: 262_226_114 },
      { remoteName: 'small-tokens.txt', localName: 'small-tokens.txt', bytes: 816_730 },
    ],
  },
  {
    id: 'whisper-turbo',
    name: 'Whisper Large-v3-Turbo',
    provider: 'OpenAI',
    backend: 'sherpa',
    languages: ['*'],
    languageSummary: '99 languages (auto-detect built-in)',
    speed: 'Moderate',
    accuracy: 'Best',
    mode: 'On pause',
    builtInAutoDetect: true,
    recommendedMinRamGb: 8,
    totalBytes: 674_716_297 + 361_080_764 + 816_730,
    summary: 'Near Whisper Large-v3 accuracy across 99 languages. Ideal for transcribing audio files on flagship phones.',
    bestFor: 'files',
    hfRepo: 'csukuangfj/sherpa-onnx-whisper-turbo',
    files: [
      { remoteName: 'turbo-encoder.int8.onnx', localName: 'turbo-encoder.int8.onnx', bytes: 674_716_297 },
      { remoteName: 'turbo-decoder.int8.onnx', localName: 'turbo-decoder.int8.onnx', bytes: 361_080_764 },
      { remoteName: 'turbo-tokens.txt', localName: 'turbo-tokens.txt', bytes: 816_730 },
    ],
  },
];

export const ALL_ASR_MODELS: AsrModelOption[] = [TINYASR_MODEL, ...EXTRA_MODELS];

export function findAsrModel(id: string | null | undefined): AsrModelOption | undefined {
  if (!id) return undefined;
  return ALL_ASR_MODELS.find((m) => m.id === id);
}

/** Languages of this app that Whisper does not know. Checked against `SherpaCatalogNative.kt`. */
const WHISPER_MISSING = ['or', 'ky', 'ku'];

export function modelSupportsLanguage(model: AsrModelOption, langCode: string): boolean {
  if (!langCode || langCode === 'all' || langCode === 'auto') return true;
  const lower = langCode.toLowerCase();
  const base = lower.split(/[-_]/)[0];
  if (model.id.startsWith('whisper-')) {
    // Only the large model was trained on Cantonese.
    return !WHISPER_MISSING.includes(base) && (base !== 'yue' || model.id === 'whisper-turbo');
  }
  if (model.languages.includes('*')) return true;
  return model.languages.some((code) => {
    const c = code.toLowerCase();
    return c === lower || c === base || c.startsWith(`${base}-`);
  });
}

/**
 * Whether Auto-detect can use this model for these languages. When it cannot, TinyASR is used.
 * Must match `SherpaCatalogNative.supportsRequest`.
 */
export function modelUsedForAuto(model: AsrModelOption, langCodes: string[]): boolean {
  if (model.backend === 'tinyasr') return true;
  if (new Set(langCodes).size > 1 && !model.builtInAutoDetect) return false;
  return langCodes.every((code) => modelSupportsLanguage(model, code));
}

export function filterModelsByLanguage(langCode: string | null | undefined): AsrModelOption[] {
  if (!langCode || langCode === 'all') return ALL_ASR_MODELS;
  const matches = ALL_ASR_MODELS.filter((m) => modelSupportsLanguage(m, langCode));
  // Rank TinyASR first (default), then language-specialized models before wildcard Whisper models
  return matches.sort((a, b) => {
    if (a.id === 'tinyasr') return -1;
    if (b.id === 'tinyasr') return 1;
    const aWild = a.languages.includes('*') ? 1 : 0;
    const bWild = b.languages.includes('*') ? 1 : 0;
    if (aWild !== bWild) return aWild - bWild;
    return a.totalBytes - b.totalBytes;
  });
}
