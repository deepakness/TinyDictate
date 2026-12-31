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

/** The model used when this language is chosen by name. */
export function engineForLanguage(
  code: string,
  activeEngine: string,
  installedIds: string[]
): AsrModelOption {
  const model = findAsrModel(activeEngine);
  return model && installedIds.includes(model.id) && modelSupportsLanguage(model, code)
    ? model
    : TINYASR_MODEL;
}

/** "Fast" for TinyASR, otherwise the model's name without the part in brackets. */
export function engineLabel(engineId: string): string {
  const model = findAsrModel(engineId);
  if (!model || model.backend === 'tinyasr') return 'Fast';
  return model.name.replace(/ \(.*\)$/, '');
}

export function qualityLabel(model: AsrModelOption, options: QualityOptions): string {
  if (model === options.more) return 'More accurate';
  if (model === options.most) return 'Most accurate';
  return engineLabel(model.id);
}
