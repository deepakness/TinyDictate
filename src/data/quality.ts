import {
  EXTRA_MODELS,
  TINYASR_MODEL,
  findAsrModel,
  modelSupportsLanguage,
  modelUsedForAuto,
  type AsrModelOption,
} from './extraModels';

/**
 * People choose how good the text should be, not a model name. For each language this picks the
 * model behind "More accurate" and "Most accurate"; every other one is listed under its own name.
 */
export interface QualityOptions {
  more?: AsrModelOption;
  most?: AsrModelOption;
  others: AsrModelOption[];
}

/** Best first. */
const MORE_ACCURATE = [
  'moonshine-base-en',
  'moonshine-base-es',
  'moonshine-base-ar',
  'gigaam-v3-ru',
  'sensevoice-small',
  'canary-180m-flash',
  'whisper-small',
];
const MOST_ACCURATE = ['parakeet-tdt-v3', 'whisper-turbo'];

/** `allCodes` are all of the user's languages, so that a model that works with Auto-detect wins. */
export function qualityOptions(code: string, allCodes: string[]): QualityOptions {
  const pick = (ids: string[]) => {
    const usable = ids
      .map((id) => findAsrModel(id)!)
      .filter((model) => modelSupportsLanguage(model, code));
    return usable.find((model) => modelUsedForAuto(model, allCodes)) ?? usable[0];
  };
  const more = pick(MORE_ACCURATE);
  const most = pick(MOST_ACCURATE);
  return {
    more,
    most,
    others: EXTRA_MODELS.filter(
      (model) => model !== more && model !== most && modelSupportsLanguage(model, code)
    ),
  };
}

/**
 * All downloadable models for the Speech models screen, best first. `other` holds those that none of
 * the user's languages can use, except the ones in `keepIds`, which are already on the phone.
 */
export function modelsForLanguages(
  codes: string[],
  keepIds: string[] = []
): { usable: AsrModelOption[]; other: AsrModelOption[] } {
  const options = codes.map((code) => qualityOptions(code, codes));
  const ranked = new Set(
    [
      ...options.map((o) => o.more),
      ...options.map((o) => o.most),
      ...options.flatMap((o) => o.others),
    ].filter((model) => model !== undefined)
  );
  for (const model of EXTRA_MODELS) if (keepIds.includes(model.id)) ranked.add(model);
  return { usable: [...ranked], other: EXTRA_MODELS.filter((model) => !ranked.has(model)) };
}

/** Whether a model is meant for audio files first, because it is too slow for most dictation. */
export function isFilesFirst(model: AsrModelOption): boolean {
  return MOST_ACCURATE.includes(model.id);
}

/** The model chosen for everything, or TinyASR when that one is no longer on the phone. */
export function chosenModel(activeEngine: string, installedIds: string[]): AsrModelOption {
  const model = findAsrModel(activeEngine);
  return model && installedIds.includes(model.id) ? model : TINYASR_MODEL;
}

/** The model used when this language is chosen by name. */
export function engineForLanguage(
  code: string,
  activeEngine: string,
  installedIds: string[]
): AsrModelOption {
  const model = chosenModel(activeEngine, installedIds);
  return modelSupportsLanguage(model, code) ? model : TINYASR_MODEL;
}

/** "Fast" for TinyASR, otherwise the model's name without the part in brackets. */
export function engineLabel(engineId: string): string {
  const model = findAsrModel(engineId);
  if (!model || model.backend === 'tinyasr') return 'Fast';
  return model.name.replace(/ \(.*\)$/, '');
}
