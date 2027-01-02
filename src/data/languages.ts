import { CORE_ASSETS, MODEL_PACKS, formatBytes } from './modelCatalog';

/**
 * People choose languages; the engine loads packs, and one pack can hold several languages.
 * This file maps between the two so the UI never has to mention packs.
 */
export interface Language {
  /** `<packFile>:<code>`, the form stored in `settings.preferredLanguages`. */
  key: string;
  code: string;
  label: string;
  nativeName?: string;
  packFile: string;
  packBytes: number;
  /** Key of the same language in a better model. */
  replacedBy?: string;
}

export interface DownloadItem {
  file: string;
  bytes: number;
}

export const LID_FILE = 'tinylid.bin';
export const VAD_FILE = 'silero_vad.onnx';

const NATIVE_NAMES: Record<string, string> = {
  ru: 'Русский', uk: 'Українська', hi: 'हिन्दी', mr: 'मराठी', ur: 'اردو', es: 'Español',
  it: 'Italiano', pt: 'Português', fr: 'Français', de: 'Deutsch', ta: 'தமிழ்', te: 'తెలుగు',
  kn: 'ಕನ್ನಡ', ml: 'മലയാളം', gu: 'ગુજરાતી', bn: 'বাংলা', pa: 'ਪੰਜਾਬੀ', si: 'සිංහල', or: 'ଓଡ଼ିଆ',
  as: 'অসমীয়া', 'zh-Hans': '简体中文', 'zh-Hant': '繁體中文', ja: '日本語', 'ja-Hira': 'ひらがな',
  'ja-Kana': 'カタカナ', ko: '한국어', ar: 'العربية', id: 'Bahasa Indonesia', ms: 'Bahasa Melayu',
  vi: 'Tiếng Việt', th: 'ไทย', lo: 'ລາວ', yue: '粵語', my: 'မြန်မာ', km: 'ខ្មែរ', tr: 'Türkçe',
  az: 'Azərbaycanca', fa: 'فارسی', he: 'עברית', 'ku-Kurmanji': 'Kurmancî', 'ku-Sorani': 'سۆرانی',
  am: 'አማርኛ', pl: 'Polski', cs: 'Čeština', sk: 'Slovenčina', nl: 'Nederlands', sv: 'Svenska',
  'no-Bokmål': 'Norsk bokmål', 'no-Nynorsk': 'Norsk nynorsk', da: 'Dansk', is: 'Íslenska',
  bg: 'Български', sr: 'Српски', sr_latn: 'Srpski', hr: 'Hrvatski', bs: 'Bosanski',
  sl: 'Slovenščina', mk: 'Македонски', hu: 'Magyar', fi: 'Suomi', et: 'Eesti', ro: 'Română',
  sq: 'Shqip', el: 'Ελληνικά', lt: 'Lietuvių', lv: 'Latviešu', be: 'Беларуская', ka: 'ქართული',
  hy: 'Հայերեն', 'uz-Latn': 'Oʻzbekcha', 'uz-Cyrl': 'Ўзбекча', kk: 'Қазақша', ky: 'Кыргызча',
  tt: 'Татарча', ba: 'Башҡортса', mn: 'Монгол', tg: 'Тоҷикӣ', tk: 'Türkmençe',
};

/** Shown first, before the alphabetical rest. */
const POPULAR_KEYS = [
  'en.tzf:en', 'hi-mr-ur.tzf:hi', 'en-es-it-pt.tzf:es', 'fr-de.tzf:fr', 'fr-de.tzf:de',
  'ar.tzf:ar', 'en-es-it-pt.tzf:pt', 'zh.tzf:zh-Hans', 'ja.tzf:ja', 'en-ru-uk.tzf:ru',
];

const EVERY_LANGUAGE: Language[] = MODEL_PACKS.flatMap((pack) =>
  pack.languages.map((lang) => ({
    key: `${pack.file}:${lang.code}`,
    code: lang.code,
    label: lang.label,
    nativeName: NATIVE_NAMES[lang.code],
    packFile: pack.file,
    packBytes: pack.compressedBytes,
    replacedBy: lang.replacedBy && `${lang.replacedBy}:${lang.code}`,
  }))
).sort((a, b) => a.label.localeCompare(b.label));

/** The languages to choose from, each in its best model. */
export const ALL_LANGUAGES = EVERY_LANGUAGE.filter((l) => !l.replacedBy);

const BY_KEY = new Map(EVERY_LANGUAGE.map((l) => [l.key.toLowerCase(), l]));

export const POPULAR_LANGUAGES: Language[] = POPULAR_KEYS.map(
  (key) => BY_KEY.get(key.toLowerCase())!
);

export function findLanguage(key: string): Language | undefined {
  return BY_KEY.get(key.toLowerCase());
}

export function languageLabel(code: string): string {
  const lower = code.toLowerCase();
  // Some models report only the base language, such as "zh".
  const match =
    ALL_LANGUAGES.find((l) => l.code.toLowerCase() === lower) ??
    ALL_LANGUAGES.find((l) => l.code.toLowerCase().startsWith(`${lower}-`));
  return match?.label ?? code.toUpperCase();
}

export const HINGLISH_LABEL = 'Hinglish';

/** How the language is written while dictating: Hindi can be written in Latin letters. */
export function writtenLanguageLabel(code: string, hinglish: boolean): string {
  return hinglish && code === 'hi' ? HINGLISH_LABEL : languageLabel(code);
}

export function searchLanguages(query: string): Language[] {
  const q = query.trim().toLowerCase();
  if (!q) return ALL_LANGUAGES;
  const matches = ALL_LANGUAGES.filter(
    (l) =>
      l.label.toLowerCase().includes(q) ||
      l.nativeName?.toLowerCase().includes(q) ||
      l.code.toLowerCase() === q ||
      (l.code === 'hi' && q.length > 2 && HINGLISH_LABEL.toLowerCase().startsWith(q))
  );
  const rank = (l: Language) =>
    l.code.toLowerCase() === q ? 0 : l.label.toLowerCase().startsWith(q) ? 1 : 2;
  return matches.sort((a, b) => rank(a) - rank(b));
}

/**
 * The user's languages. Must match `ModelCatalogNative.resolveAutoCandidates`: an installed pack
 * with no chosen language counts as its first language, unless another pack has that one. Chosen languages whose pack is not on the
 * device yet are included too, so the UI can show them downloading.
 */
export function resolveUserLanguages(installedFiles: string[], preferred: string[]): Language[] {
  const result: Language[] = [];
  const covered = new Set<string>();
  const add = (language: Language | undefined) => {
    if (!language || result.includes(language)) return;
    result.push(language);
    covered.add(language.packFile);
  };
  preferred.forEach((key) => add(findLanguage(key)));
  for (const pack of MODEL_PACKS) {
    if (installedFiles.includes(pack.file) && !covered.has(pack.file)) {
      const { code } = pack.languages[0];
      if (!result.some((l) => l.code === code)) add(findLanguage(`${pack.file}:${code}`));
    }
  }
  return result;
}

/** Picks languages from the device's locales, e.g. `['hi-IN', 'en-IN']`. Falls back to English. */
export function suggestLanguages(deviceTags: string[]): string[] {
  const keys: string[] = [];
  for (const tag of deviceTags) {
    const [base, ...rest] = tag.toLowerCase().split(/[-_]/);
    const candidates = [...POPULAR_LANGUAGES, ...ALL_LANGUAGES];
    // Norwegian is reported as "nb" or "nn"; the catalog uses "no-…". Older Android says "in" and "iw".
    const alias =
      ({ nb: 'no-bokmål', no: 'no-bokmål', nn: 'no-nynorsk', in: 'id', iw: 'he' } as Record<string, string>)[base];
    const traditional = rest.some((part) => ['hant', 'tw', 'hk', 'mo'].includes(part));
    const wanted = alias ?? (base === 'zh' ? (traditional ? 'zh-hant' : 'zh-hans') : base);
    const match =
      candidates.find((l) => l.code.toLowerCase() === wanted) ??
      candidates.find((l) => l.code.toLowerCase().startsWith(`${wanted}-`));
    if (match && !keys.includes(match.key)) keys.push(match.key);
  }
  return keys.length > 0 ? keys.slice(0, 3) : [POPULAR_LANGUAGES[0].key];
}

/** Everything still to be downloaded for these languages, shared engine files first. */
export function missingDownloads(languageKeys: string[], installedFiles: string[]): DownloadItem[] {
  const packs = new Set(languageKeys.map((key) => findLanguage(key)?.packFile));
  return [...CORE_ASSETS, ...MODEL_PACKS.filter((p) => packs.has(p.file))]
    .filter((asset) => !installedFiles.includes(asset.file))
    .map(toDownload);
}

const toDownload = (asset: { file: string; compressedBytes: number }): DownloadItem => ({
  file: asset.file,
  bytes: asset.compressedBytes,
});

/** The same languages, each in its best model. */
export function upgradeLanguages(languages: Language[]): Language[] {
  return [...new Set(languages.map((l) => (l.replacedBy && findLanguage(l.replacedBy)) || l))];
}

/** Better models for languages the user has: replacements first, then new versions of the same file. */
export function availableUpdates(
  languages: Language[],
  installedFiles: string[],
  outdatedFiles: string[]
): DownloadItem[] {
  const replaced = languages.filter((l) => l.replacedBy && installedFiles.includes(l.packFile));
  const packs = new Set(upgradeLanguages(replaced).map((l) => l.packFile));
  const wanted = (p: { file: string }) => packs.has(p.file) && !installedFiles.includes(p.file);
  // A model that is about to be replaced is not worth updating.
  const kept = new Set(upgradeLanguages(languages).map((l) => l.packFile));
  const outdated = [
    ...CORE_ASSETS.filter((a) => outdatedFiles.includes(a.file)),
    ...MODEL_PACKS.filter((p) => outdatedFiles.includes(p.file) && kept.has(p.file)),
  ];
  return [...MODEL_PACKS.filter(wanted), ...outdated].map(toDownload);
}

/** Leaves out languages the user already has, in this model or an older one. */
export function notYetChosen(list: Language[], chosen: Language[]): Language[] {
  const mine = new Set(chosen.flatMap((l) => [l.key, l.replacedBy]));
  return list.filter((l) => !mine.has(l.key));
}

/** What adding this language would download, given the files that are covered already. */
export function downloadSizeLabel(language: Language, covered: (string | undefined)[]): string {
  return covered.includes(language.packFile)
    ? 'No extra download'
    : formatBytes(language.packBytes);
}

export function totalBytes(items: DownloadItem[]): number {
  return items.reduce((sum, item) => sum + item.bytes, 0);
}
