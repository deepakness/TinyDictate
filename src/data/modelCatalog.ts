export interface LanguageOption {
  code: string;
  label: string;
  /** Pack with a better model for this language. People who have this one are offered that one. */
  replacedBy?: string;
}

export interface ModelPackInfo {
  /** Uncompressed filename stored on disk, e.g. "en-ru-uk.tzf" */
  file: string;
  name: string;
  region: 'Popular' | 'South Asia' | 'Europe' | 'East & SE Asia' | 'Middle East & Africa' | 'Central Asia';
  compressedBytes: number;
  languages: LanguageOption[];
}

export interface CoreAssetInfo {
  file: string;
  name: string;
  description: string;
  compressedBytes: number;
  required: boolean;
}

export const LID_ASSET: CoreAssetInfo = {
  file: 'tinylid.bin',
  name: 'TinyLID Auto-Detect',
  description: 'Automatic spoken language detection across your installed packs',
  compressedBytes: 3877996,
  required: false,
};

export const CORE_ASSETS: CoreAssetInfo[] = [
  {
    file: 'silero_vad.onnx',
    name: 'Silero VAD',
    description: 'Voice activity & end-of-turn detection (required)',
    compressedBytes: 1936861,
    required: true,
  },
  {
    file: 'tinypar.tpar',
    name: 'TinyPar Paragraph Splitter',
    description: 'Automatic paragraph formatting for long dictations (>300 chars)',
    compressedBytes: 714826,
    required: false,
  },
  LID_ASSET,
];

export const MODEL_PACKS: ModelPackInfo[] = [
  {
    file: 'en.tzf',
    name: 'English',
    region: 'Popular',
    compressedBytes: 35370459,
    languages: [{ code: 'en', label: 'English' }],
  },
  {
    file: 'en-ru-uk.tzf',
    name: 'English, Russian, Ukrainian',
    region: 'Popular',
    compressedBytes: 33400935,
    languages: [
      { code: 'en', label: 'English', replacedBy: 'en.tzf' },
      { code: 'ru', label: 'Russian' },
      { code: 'uk', label: 'Ukrainian' },
    ],
  },
  {
    file: 'hi-mr-ur.tzf',
    name: 'Hindi, Marathi, Urdu',
    region: 'South Asia',
    compressedBytes: 31845599,
    languages: [
      { code: 'hi', label: 'Hindi' },
      { code: 'mr', label: 'Marathi' },
      { code: 'ur', label: 'Urdu' },
    ],
  },
  {
    file: 'en-es-it-pt.tzf',
    name: 'Spanish, Italian, Portuguese',
    region: 'Popular',
    compressedBytes: 32201841,
    languages: [
      { code: 'es', label: 'Spanish' },
      { code: 'it', label: 'Italian' },
      { code: 'pt', label: 'Portuguese' },
    ],
  },
  {
    file: 'fr-de.tzf',
    name: 'French, German',
    region: 'Popular',
    compressedBytes: 32274593,
    languages: [
      { code: 'fr', label: 'French' },
      { code: 'de', label: 'German' },
    ],
  },
  {
    file: 'ta-te-kn-ml.tzf',
    name: 'Tamil, Telugu, Kannada, Malayalam',
    region: 'South Asia',
    compressedBytes: 38749394,
    languages: [
      { code: 'ta', label: 'Tamil' },
      { code: 'te', label: 'Telugu' },
      { code: 'kn', label: 'Kannada' },
      { code: 'ml', label: 'Malayalam' },
    ],
  },
  {
    file: 'gu-bn-pa-si-or-as.tzf',
    name: 'Gujarati, Bengali, Punjabi, Sinhala, Odia, Assamese',
    region: 'South Asia',
    compressedBytes: 38290793,
    languages: [
      { code: 'gu', label: 'Gujarati' },
      { code: 'bn', label: 'Bengali' },
      { code: 'pa', label: 'Punjabi' },
      { code: 'si', label: 'Sinhala' },
      { code: 'or', label: 'Odia' },
      { code: 'as', label: 'Assamese' },
    ],
  },
  {
    file: 'bn.tzf',
    name: 'Bengali (Dedicated)',
    region: 'South Asia',
    compressedBytes: 35834382,
    languages: [{ code: 'bn', label: 'Bengali (dedicated)' }],
  },
  {
    file: 'zh.tzf',
    name: 'Chinese (Simplified, Traditional)',
    region: 'East & SE Asia',
    compressedBytes: 37248441,
    languages: [
      { code: 'zh-Hans', label: 'Chinese (Simplified)' },
      { code: 'zh-Hant', label: 'Chinese (Traditional)' },
    ],
  },
  {
    file: 'ja.tzf',
    name: 'Japanese',
    region: 'East & SE Asia',
    compressedBytes: 38764152,
    languages: [
      { code: 'ja', label: 'Japanese' },
      { code: 'ja-Hira', label: 'Japanese (Hiragana)' },
      { code: 'ja-Kana', label: 'Japanese (Katakana)' },
    ],
  },
  {
    file: 'ko.tzf',
    name: 'Korean',
    region: 'East & SE Asia',
    compressedBytes: 37771646,
    languages: [{ code: 'ko', label: 'Korean' }],
  },
  {
    file: 'ar.tzf',
    name: 'Arabic (Standard + Dialects)',
    region: 'Middle East & Africa',
    compressedBytes: 31288207,
    languages: [
      { code: 'ar', label: 'Arabic (MSA)' },
      { code: 'ar-EG', label: 'Arabic (Egypt)' },
      { code: 'ar-Levantine', label: 'Arabic (Levantine)' },
      { code: 'ar-Gulf', label: 'Arabic (Gulf)' },
      { code: 'ar-MA', label: 'Arabic (Morocco)' },
    ],
  },
  {
    file: 'id-ms.tzf',
    name: 'Indonesian, Malay',
    region: 'East & SE Asia',
    compressedBytes: 31307751,
    languages: [
      { code: 'id', label: 'Indonesian' },
      { code: 'ms', label: 'Malay' },
    ],
  },
  {
    file: 'vi.tzf',
    name: 'Vietnamese',
    region: 'East & SE Asia',
    compressedBytes: 36794081,
    languages: [{ code: 'vi', label: 'Vietnamese' }],
  },
  {
    file: 'th-lo.tzf',
    name: 'Thai, Lao',
    region: 'East & SE Asia',
    compressedBytes: 36804890,
    languages: [
      { code: 'th', label: 'Thai' },
      { code: 'lo', label: 'Lao' },
    ],
  },
  {
    file: 'yue.tzf',
    name: 'Cantonese',
    region: 'East & SE Asia',
    compressedBytes: 39728127,
    languages: [{ code: 'yue', label: 'Cantonese' }],
  },
  {
    file: 'my.tzf',
    name: 'Burmese',
    region: 'East & SE Asia',
    compressedBytes: 35838550,
    languages: [{ code: 'my', label: 'Burmese' }],
  },
  {
    file: 'en-km.tzf',
    name: 'Khmer',
    region: 'East & SE Asia',
    compressedBytes: 30127841,
    languages: [{ code: 'km', label: 'Khmer' }],
  },
  {
    file: 'tr-az.tzf',
    name: 'Turkish, Azerbaijani',
    region: 'Middle East & Africa',
    compressedBytes: 31313514,
    languages: [
      { code: 'tr', label: 'Turkish' },
      { code: 'az', label: 'Azerbaijani' },
    ],
  },
  {
    file: 'fa.tzf',
    name: 'Persian',
    region: 'Middle East & Africa',
    compressedBytes: 35815700,
    languages: [{ code: 'fa', label: 'Persian' }],
  },
  {
    file: 'he.tzf',
    name: 'Hebrew',
    region: 'Middle East & Africa',
    compressedBytes: 37799563,
    languages: [{ code: 'he', label: 'Hebrew' }],
  },
  {
    file: 'ku.tzf',
    name: 'Kurdish (Kurmanji, Sorani)',
    region: 'Middle East & Africa',
    compressedBytes: 36787172,
    languages: [
      { code: 'ku-Kurmanji', label: 'Kurdish (Kurmanji)' },
      { code: 'ku-Sorani', label: 'Kurdish (Sorani)' },
    ],
  },
  {
    file: 'am.tzf',
    name: 'Amharic',
    region: 'Middle East & Africa',
    compressedBytes: 36730123,
    languages: [{ code: 'am', label: 'Amharic' }],
  },
  {
    file: 'pl-cs-sk.tzf',
    name: 'Polish, Czech, Slovak',
    region: 'Europe',
    compressedBytes: 31813790,
    languages: [
      { code: 'pl', label: 'Polish' },
      { code: 'cs', label: 'Czech' },
      { code: 'sk', label: 'Slovak' },
    ],
  },
  {
    file: 'nl-sv-no-da-is-af.tzf',
    name: 'Dutch, Swedish, Norwegian, Danish, Icelandic, Afrikaans',
    region: 'Europe',
    compressedBytes: 38278216,
    languages: [
      { code: 'nl', label: 'Dutch' },
      { code: 'sv', label: 'Swedish' },
      { code: 'no-Bokmål', label: 'Norwegian (Bokmål)' },
      { code: 'no-Nynorsk', label: 'Norwegian (Nynorsk)' },
      { code: 'da', label: 'Danish' },
      { code: 'is', label: 'Icelandic' },
      { code: 'af', label: 'Afrikaans' },
    ],
  },
  {
    file: 'bg-sr-hr-bs-sl-mk.tzf',
    name: 'Bulgarian, Serbian, Croatian, Bosnian, Slovenian, Macedonian',
    region: 'Europe',
    compressedBytes: 36792926,
    languages: [
      { code: 'bg', label: 'Bulgarian' },
      { code: 'sr', label: 'Serbian (Cyrillic)' },
      { code: 'sr_latn', label: 'Serbian (Latin)' },
      { code: 'hr', label: 'Croatian' },
      { code: 'bs', label: 'Bosnian' },
      { code: 'sl', label: 'Slovenian' },
      { code: 'mk', label: 'Macedonian' },
    ],
  },
  {
    file: 'hu-fi-et.tzf',
    name: 'Hungarian, Finnish, Estonian',
    region: 'Europe',
    compressedBytes: 37774766,
    languages: [
      { code: 'hu', label: 'Hungarian' },
      { code: 'fi', label: 'Finnish' },
      { code: 'et', label: 'Estonian' },
    ],
  },
  {
    file: 'ro-sq.tzf',
    name: 'Romanian, Albanian',
    region: 'Europe',
    compressedBytes: 36809390,
    languages: [
      { code: 'ro', label: 'Romanian' },
      { code: 'sq', label: 'Albanian' },
    ],
  },
  {
    file: 'el.tzf',
    name: 'Greek',
    region: 'Europe',
    compressedBytes: 35845004,
    languages: [{ code: 'el', label: 'Greek' }],
  },
  {
    file: 'lt-lv.tzf',
    name: 'Lithuanian, Latvian',
    region: 'Europe',
    compressedBytes: 36807639,
    languages: [
      { code: 'lt', label: 'Lithuanian' },
      { code: 'lv', label: 'Latvian' },
    ],
  },
  {
    file: 'be.tzf',
    name: 'Belarusian',
    region: 'Europe',
    compressedBytes: 36771925,
    languages: [{ code: 'be', label: 'Belarusian' }],
  },
  {
    file: 'ka-hy.tzf',
    name: 'Georgian, Armenian',
    region: 'Central Asia',
    compressedBytes: 36813389,
    languages: [
      { code: 'ka', label: 'Georgian' },
      { code: 'hy', label: 'Armenian' },
    ],
  },
  {
    file: 'uz.tzf',
    name: 'Uzbek',
    region: 'Central Asia',
    compressedBytes: 34192850,
    languages: [
      { code: 'uz-Latn', label: 'Uzbek (Latin)' },
      { code: 'uz-Cyrl', label: 'Uzbek (Cyrillic)' },
      { code: 'uz-Latin-Russian', label: 'Uzbek (Mixed)' },
    ],
  },
  {
    file: 'kk-ky.tzf',
    name: 'Kazakh, Kyrgyz',
    region: 'Central Asia',
    compressedBytes: 37766871,
    languages: [
      { code: 'kk', label: 'Kazakh' },
      { code: 'ky', label: 'Kyrgyz' },
    ],
  },
  {
    file: 'tt-ba.tzf',
    name: 'Tatar, Bashkir',
    region: 'Central Asia',
    compressedBytes: 37754690,
    languages: [
      { code: 'tt', label: 'Tatar' },
      { code: 'ba', label: 'Bashkir' },
    ],
  },
  {
    file: 'mn.tzf',
    name: 'Mongolian',
    region: 'Central Asia',
    compressedBytes: 36715471,
    languages: [{ code: 'mn', label: 'Mongolian' }],
  },
  {
    file: 'tg.tzf',
    name: 'Tajik',
    region: 'Central Asia',
    compressedBytes: 36742404,
    languages: [{ code: 'tg', label: 'Tajik' }],
  },
  {
    file: 'tk.tzf',
    name: 'Turkmen',
    region: 'Central Asia',
    compressedBytes: 36778359,
    languages: [{ code: 'tk', label: 'Turkmen' }],
  },
];

export function formatBytes(bytes: number): string {
  if (bytes <= 0) return '0 B';
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`;
  const mb = bytes / (1024 * 1024);
  return `${mb < 10 ? mb.toFixed(1) : Math.round(mb)} MB`;
}
