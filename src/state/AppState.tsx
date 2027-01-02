import {
  addTinyAsrListener,
  getNativeModule,
  isNativeModuleAvailable,
  type DictationSettings,
  type InstalledModel,
  type ModelDownloadProgressEvent,
  type SetupStatus,
  type SherpaDownloadProgressEvent,
} from '@native';
import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { AppState as NativeAppState } from 'react-native';

import { findAsrModel, modelSupportsLanguage } from '@/data/extraModels';
import {
  LID_FILE,
  VAD_FILE,
  availableUpdates,
  findLanguage,
  missingDownloads,
  resolveUserLanguages,
  upgradeLanguages,
  type DownloadItem,
  type Language,
} from '@/data/languages';
import { CORE_ASSETS } from '@/data/modelCatalog';

export interface Download extends DownloadItem {
  status: 'queued' | 'active' | 'failed';
  /** 0 to 1 */
  progress: number;
}

export interface SherpaDownloadState {
  modelId: string;
  status: 'active' | 'failed';
  progress: number;
  downloadedBytes: number;
  totalBytes: number;
  error?: string;
}

export const DEFAULT_SETTINGS: DictationSettings = {
  activePackFile: 'en.tzf',
  activeLanguage: 'auto',
  activeEngine: 'tinyasr',
  fileEngine: 'auto',
  autoStartListening: true,
  autoSwitchBack: false,
  autoStopOnSilence: true,
  autoSwitchLanguageMidDictation: true,
  beamWidth: 4,
  enableParagraphs: true,
  hapticFeedback: true,
  idleUnloadSeconds: 60,
  onboardingCompleted: false,
  themeMode: 'system',
  preferredLanguages: [],
  lastDetectedLanguage: '',
  customWords: '',
  hinglish: false,
  floatingButtonAgreed: false,
};

/** Keeps the old object when nothing changed, so frequent refreshes do not re-render the app. */
const keepIfSame =
  <T,>(next: T) =>
  (current: T): T =>
    JSON.stringify(current) === JSON.stringify(next) ? current : next;

interface AppStateValue {
  ready: boolean;
  deviceRamGb: number;
  settings: DictationSettings;
  setup: SetupStatus | null;
  /** The user's languages, including ones that are still downloading. */
  languages: Language[];
  installedFiles: string[];
  installedSherpaModels: InstalledModel[];
  installedSherpaIds: string[];
  partialSherpaModels: InstalledModel[];
  sherpaDownloads: Record<string, SherpaDownloadState>;
  /** At least one language or Sherpa model can be dictated right now. */
  canDictate: boolean;
  hasAutoDetect: boolean;
  downloads: Download[];
  /** Combined progress of the current downloads, 0 to 1. */
  downloadProgress: number;
  downloadError: string | null;
  /** Better versions of models the user has, until they are downloaded. */
  modelUpdates: DownloadItem[];
  /** The current models keep working until the new ones are ready. */
  updateModels: () => void;
  cancelModelUpdates: () => void;
  refresh: () => Promise<void>;
  updateSettings: (patch: Partial<DictationSettings>) => Promise<void>;
  setLanguages: (keys: string[]) => Promise<void>;
  addLanguage: (language: Language) => Promise<void>;
  removeLanguage: (language: Language) => Promise<void>;
  /** [hinglish] also changes how Hindi is written. */
  selectLanguage: (language: Language | 'auto', hinglish?: boolean) => Promise<void>;
  /** Starts using the model once it is downloaded. */
  downloadSherpaModel: (modelId: string, use: 'everywhere' | 'files') => Promise<void>;
  cancelSherpaDownload: (modelId: string) => void;
  deleteSherpaModel: (modelId: string) => Promise<void>;
  /** Downloads whatever the chosen languages still need. Also used to retry. */
  resumeDownloads: () => void;
}

const AppStateContext = createContext<AppStateValue | null>(null);

export function useAppState(): AppStateValue {
  const value = useContext(AppStateContext);
  if (!value) throw new Error('useAppState must be used inside AppStateProvider');
  return value;
}

export function AppStateProvider({ children }: { children: ReactNode }) {
  const [ready, setReady] = useState(false);
  const [timesOpened, setTimesOpened] = useState(0);
  const [deviceRamGb, setDeviceRamGb] = useState(6);
  const [settings, setSettings] = useState(DEFAULT_SETTINGS);
  const [setup, setSetup] = useState<SetupStatus | null>(null);
  const [models, setModels] = useState<InstalledModel[]>([]);
  const [installedSherpaModels, setInstalledSherpaModels] = useState<InstalledModel[]>([]);
  const [partialSherpaModels, setPartialSherpaModels] = useState<InstalledModel[]>([]);
  const [sherpaDownloads, setSherpaDownloads] = useState<Record<string, SherpaDownloadState>>({});
  const [downloads, setDownloads] = useState<Download[]>([]);
  const [finishedBytes, setFinishedBytes] = useState(0);
  const [downloadError, setDownloadError] = useState<string | null>(null);

  const refresh = useCallback(async () => {
    if (isNativeModuleAvailable) {
      const native = getNativeModule();
      try {
        const [nextSetup, nextModels, nextSherpa, nextPartial, nextSettings, info] = await Promise.all([
          native.getSetupStatus(),
          native.getInstalledModels(),
          native.getInstalledSherpaModels(),
          native.getPartialSherpaModels(),
          native.getSettings(),
          native.getEngineInfo(),
        ]);
        setSetup(keepIfSame<SetupStatus | null>(nextSetup));
        setModels(keepIfSame(nextModels));
        setInstalledSherpaModels(keepIfSame(nextSherpa));
        setPartialSherpaModels(keepIfSame(nextPartial));
        setSettings(keepIfSame(nextSettings));
        if (info.deviceRamGb > 0) setDeviceRamGb(info.deviceRamGb);
      } catch (error) {
        console.warn('Could not read the app state', error);
      }
    }
    setReady(true);
  }, []);

  useEffect(() => {
    const appSub = NativeAppState.addEventListener('change', (state) => {
      if (state !== 'active') return;
      setTimesOpened((times) => times + 1);
      refresh();
    });

    // eslint-disable-next-line react-hooks/set-state-in-effect -- initial load from native storage
    refresh();
    return () => appSub.remove();
  }, [refresh]);

  const updateSettings = useCallback(async (patch: Partial<DictationSettings>) => {
    setSettings((current) => ({ ...current, ...patch }));
    if (isNativeModuleAvailable) setSettings(await getNativeModule().updateSettings(patch));
  }, []);

  // TinyASR downloads run one at a time. The ref is the queue; the state mirrors it for rendering.
  const queue = useRef<Download[]>([]);
  const working = useRef(false);
  const publish = useCallback((next: Download[]) => {
    queue.current = next;
    setDownloads(next);
  }, []);
  const patchDownload = useCallback(
    (file: string, patch: Partial<Download>) =>
      publish(queue.current.map((d) => (d.file === file ? { ...d, ...patch } : d))),
    [publish]
  );

  useEffect(() => {
    const subs = [
      addTinyAsrListener<ModelDownloadProgressEvent>(
        'onModelDownloadProgress',
        ({ fileName, progress }) => patchDownload(fileName, { progress })
      ),
      addTinyAsrListener<SherpaDownloadProgressEvent>(
        'onSherpaDownloadProgress',
        ({ modelId, downloadedBytes, totalBytes, progress }) => {
          setSherpaDownloads((prev) => ({
            ...prev,
            [modelId]: {
              modelId,
              status: 'active',
              progress,
              downloadedBytes,
              totalBytes,
            },
          }));
        }
      ),
    ];
    return () => subs.forEach((s) => s.remove());
  }, [patchDownload]);

  const runQueue = useCallback(async () => {
    if (working.current || !isNativeModuleAvailable) return;
    working.current = true;
    const native = getNativeModule();
    let next: Download | undefined;
    while ((next = queue.current.find((d) => d.status === 'queued'))) {
      const { file, bytes } = next;
      patchDownload(file, { status: 'active', progress: 0 });
      try {
        await native.downloadModel(file, bytes);
        setFinishedBytes((total) => total + bytes);
        setModels(await native.getInstalledModels());
        publish(queue.current.filter((d) => d.file !== file));
      } catch (error) {
        if (queue.current.some((d) => d.file === file)) {
          patchDownload(file, { status: 'failed', progress: 0 });
          setDownloadError(error instanceof Error ? error.message : 'Download failed');
        }
      }
    }
    working.current = false;
    if (queue.current.length === 0) setFinishedBytes(0);
    await refresh();
  }, [patchDownload, publish, refresh]);

  const enqueue = useCallback(
    (items: DownloadItem[]) => {
      const running = queue.current.filter((d) => d.status !== 'failed');
      const added = items
        .filter((item) => !running.some((d) => d.file === item.file))
        .map(({ file, bytes }): Download => ({ file, bytes, status: 'queued', progress: 0 }));
      setDownloadError(null);
      publish([...running, ...added]);
      runQueue();
    },
    [publish, runQueue]
  );

  const downloadFor = useCallback(
    (keys: string[]) => enqueue(missingDownloads(keys, models.map((m) => m.fileName))),
    [enqueue, models]
  );

  const ensureVadDownloaded = useCallback(() => {
    const installed = models.map((m) => m.fileName);
    if (installed.includes(VAD_FILE)) return;
    const vadAsset = CORE_ASSETS.find((a) => a.file === VAD_FILE);
    if (!vadAsset) return;
    const running = queue.current.filter((d) => d.status !== 'failed');
    if (running.some((d) => d.file === VAD_FILE)) return;
    publish([
      ...running,
      { file: vadAsset.file, bytes: vadAsset.compressedBytes, status: 'queued', progress: 0 },
    ]);
    runQueue();
  }, [models, publish, runQueue]);

  const installedFiles = useMemo(() => models.map((m) => m.fileName), [models]);
  const installedSherpaIds = useMemo(
    () => installedSherpaModels.map((m) => m.fileName),
    [installedSherpaModels]
  );
  const languages = useMemo(
    () => resolveUserLanguages(installedFiles, settings.preferredLanguages),
    [installedFiles, settings.preferredLanguages]
  );

  /** Drops downloads and files of packs that none of the remaining languages use. */
  const releasePacks = useCallback(
    async (packs: string[], remaining: Language[]) => {
      const native = getNativeModule();
      // A better model for a remaining language may still be downloading.
      const needed = [...remaining, ...upgradeLanguages(remaining)].map((l) => l.packFile);
      const unused = packs.filter((pack) => !needed.includes(pack));
      const wasActive = queue.current.filter((d) => unused.includes(d.file) && d.status === 'active');
      publish(queue.current.filter((d) => !unused.includes(d.file)));
      wasActive.forEach((d) => native.cancelDownload(d.file));
      for (const pack of unused) {
        if (installedFiles.includes(pack)) await native.deleteModel(pack);
      }
    },
    [installedFiles, publish]
  );

  const saveLanguages = useCallback(
    async (next: Language[]) => {
      const patch: Partial<DictationSettings> = { preferredLanguages: next.map((l) => l.key) };
      // The language may have moved to another model.
      const sameCode = next.filter((l) => l.code === settings.activeLanguage);
      const selected = sameCode.find((l) => l.packFile === settings.activePackFile) ?? sameCode[0];
      if (selected) {
        patch.activePackFile = selected.packFile;
      } else if (next.length > 0) {
        patch.activeLanguage = 'auto';
        patch.activePackFile = next[0].packFile;
      }
      if (isNativeModuleAvailable) {
        const packs = [...languages, ...upgradeLanguages(languages)].map((l) => l.packFile);
        await releasePacks([...new Set(packs)], next);
        // Extra models are reached through a language, so do not leave one behind that none can use.
        const native = getNativeModule();
        const unused = [...installedSherpaModels, ...partialSherpaModels]
          .map((m) => m.fileName)
          .filter((id) => {
            const model = findAsrModel(id);
            return (
              model &&
              !model.languages.includes('*') &&
              !sherpaDownloads[id] &&
              !next.some((l) => modelSupportsLanguage(model, l.code))
            );
          });
        for (const id of unused) {
          await native.deleteSherpaModel(id);
          if (settings.activeEngine === id) patch.activeEngine = 'tinyasr';
          if (settings.fileEngine === id) patch.fileEngine = 'auto';
        }
      }
      await updateSettings(patch);
      await refresh();
    },
    [
      installedSherpaModels,
      languages,
      partialSherpaModels,
      refresh,
      releasePacks,
      settings,
      sherpaDownloads,
      updateSettings,
    ]
  );

  const setLanguages = useCallback(
    async (keys: string[]) => {
      const next = keys.map(findLanguage).filter((l): l is Language => Boolean(l));
      await saveLanguages(next);
      downloadFor(keys);
    },
    [downloadFor, saveLanguages]
  );

  const addLanguage = useCallback(
    (language: Language) => setLanguages([...languages.map((l) => l.key), language.key]),
    [languages, setLanguages]
  );

  const removeLanguage = useCallback(
    (language: Language) => saveLanguages(languages.filter((l) => l.key !== language.key)),
    [languages, saveLanguages]
  );

  const selectLanguage = useCallback(
    async (language: Language | 'auto', hinglish?: boolean) => {
      if (language !== 'auto') {
        await updateSettings({
          activeLanguage: language.code,
          activePackFile: language.packFile,
          ...(hinglish === undefined ? null : { hinglish }),
        });
        return;
      }
      await updateSettings({ activeLanguage: 'auto' });
      if (languages.length > 1) downloadFor(languages.map((l) => l.key));
    },
    [downloadFor, languages, updateSettings]
  );

  const downloadSherpaModel = useCallback(
    async (modelId: string, use: 'everywhere' | 'files') => {
      if (!isNativeModuleAvailable) return;
      ensureVadDownloaded();
      const spec = findAsrModel(modelId);
      setSherpaDownloads((prev) => ({
        ...prev,
        [modelId]: {
          modelId,
          status: 'active',
          progress: 0,
          downloadedBytes: 0,
          totalBytes: spec?.totalBytes ?? 0,
        },
      }));
      try {
        await getNativeModule().downloadSherpaModel(modelId);
        await updateSettings(
          use === 'files' ? { fileEngine: modelId } : { activeEngine: modelId }
        );
        setSherpaDownloads((prev) => {
          const next = { ...prev };
          delete next[modelId];
          return next;
        });
        await refresh();
      } catch (error) {
        const message = error instanceof Error ? error.message : 'Download failed';
        if (message.toLowerCase().includes('cancelled')) {
          setSherpaDownloads((prev) => {
            const next = { ...prev };
            delete next[modelId];
            return next;
          });
        } else {
          setSherpaDownloads((prev) => ({
            ...prev,
            [modelId]: {
              modelId,
              status: 'failed',
              progress: 0,
              downloadedBytes: 0,
              totalBytes: spec?.totalBytes ?? 0,
              error: message,
            },
          }));
        }
        await refresh();
      }
    },
    [ensureVadDownloaded, refresh, updateSettings]
  );

  const cancelSherpaDownload = useCallback(
    (modelId: string) => {
      if (!isNativeModuleAvailable) return;
      getNativeModule().cancelSherpaDownload(modelId);
      setSherpaDownloads((prev) => {
        const next = { ...prev };
        delete next[modelId];
        return next;
      });
      refresh();
    },
    [refresh]
  );

  const deleteSherpaModel = useCallback(
    async (modelId: string) => {
      if (!isNativeModuleAvailable) return;
      await getNativeModule().deleteSherpaModel(modelId);
      const patch: Partial<DictationSettings> = {};
      if (settings.activeEngine === modelId) patch.activeEngine = 'tinyasr';
      if (settings.fileEngine === modelId) patch.fileEngine = 'auto';
      if (Object.keys(patch).length > 0) await updateSettings(patch);
      await refresh();
    },
    [refresh, settings.activeEngine, settings.fileEngine, updateSettings]
  );

  const resumeDownloads = useCallback(() => {
    const failed = queue.current.filter((d) => d.status === 'failed');
    const missing = missingDownloads(languages.map((l) => l.key), installedFiles);
    enqueue([...failed, ...missing.filter((item) => !failed.some((d) => d.file === item.file))]);
  }, [enqueue, installedFiles, languages]);

  const modelUpdates = useMemo(
    () =>
      availableUpdates(
        languages,
        installedFiles,
        models.filter((m) => m.outdated).map((m) => m.fileName)
      ),
    [installedFiles, languages, models]
  );

  const updateModels = useCallback(() => enqueue(modelUpdates), [enqueue, modelUpdates]);

  const cancelModelUpdates = useCallback(() => {
    const isUpdate = (d: Download) => modelUpdates.some((u) => u.file === d.file);
    const active = queue.current.filter((d) => isUpdate(d) && d.status === 'active');
    publish(queue.current.filter((d) => !isUpdate(d)));
    active.forEach((d) => getNativeModule().cancelDownload(d.file));
  }, [modelUpdates, publish]);

  // Moves languages to their better model once it is here and loads, then drops the old one. Anything
  // that gets in the way, such as a dictation in progress, leaves it for the next time the app opens.
  const upgrading = useRef(false);
  useEffect(() => {
    const next = upgradeLanguages(languages);
    const packs = next.filter((l) => !languages.includes(l)).map((l) => l.packFile);
    if (packs.length === 0 || !packs.every((p) => installedFiles.includes(p))) return;
    if (upgrading.current || !isNativeModuleAvailable) return;
    upgrading.current = true;
    (async () => {
      for (const pack of packs) {
        if (!(await getNativeModule().checkModel(pack))) return;
      }
      await saveLanguages(next);
    })()
      .catch((error) => console.warn('Could not switch to the better model', error))
      .finally(() => {
        upgrading.current = false;
      });
  }, [installedFiles, languages, saveLanguages, timesOpened]);

  const pendingBytes = downloads.reduce((sum, d) => sum + d.bytes, 0);
  const loadedBytes = downloads.reduce((sum, d) => sum + d.bytes * d.progress, finishedBytes);
  const downloadProgress =
    downloads.length > 0 ? loadedBytes / (pendingBytes + finishedBytes) : 1;

  const hasActiveSherpa =
    settings.activeEngine !== 'tinyasr' && installedSherpaIds.includes(settings.activeEngine);

  const value = useMemo<AppStateValue>(
    () => ({
      ready,
      deviceRamGb,
      settings,
      setup,
      languages,
      installedFiles,
      installedSherpaModels,
      installedSherpaIds,
      partialSherpaModels,
      sherpaDownloads,
      canDictate:
        installedFiles.includes(VAD_FILE) &&
        (hasActiveSherpa || installedFiles.some((f) => f.endsWith('.tzf'))),
      hasAutoDetect: installedFiles.includes(LID_FILE),
      downloads,
      downloadProgress,
      downloadError,
      modelUpdates,
      updateModels,
      cancelModelUpdates,
      refresh,
      updateSettings,
      setLanguages,
      addLanguage,
      removeLanguage,
      selectLanguage,
      downloadSherpaModel,
      cancelSherpaDownload,
      deleteSherpaModel,
      resumeDownloads,
    }),
    [
      ready,
      deviceRamGb,
      settings,
      setup,
      languages,
      installedFiles,
      installedSherpaModels,
      installedSherpaIds,
      partialSherpaModels,
      sherpaDownloads,
      hasActiveSherpa,
      downloads,
      downloadProgress,
      downloadError,
      modelUpdates,
      updateModels,
      cancelModelUpdates,
      refresh,
      updateSettings,
      setLanguages,
      addLanguage,
      removeLanguage,
      selectLanguage,
      downloadSherpaModel,
      cancelSherpaDownload,
      deleteSherpaModel,
      resumeDownloads,
    ]
  );

  return <AppStateContext value={value}>{children}</AppStateContext>;
}
