import {
  addTinyAsrListener,
  getNativeModule,
  isNativeModuleAvailable,
  type DictationSettings,
  type InstalledModel,
  type ModelDownloadProgressEvent,
  type SetupStatus,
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

import {
  LID_FILE,
  VAD_FILE,
  findLanguage,
  missingDownloads,
  resolveUserLanguages,
  type DownloadItem,
  type Language,
} from '@/data/languages';
import { getDownloadUrl } from '@/data/modelCatalog';

export interface Download extends DownloadItem {
  status: 'queued' | 'active' | 'failed';
  /** 0 to 1 */
  progress: number;
}

export const DEFAULT_SETTINGS: DictationSettings = {
  activePackFile: 'en-ru-uk.tzf',
  activeLanguage: 'auto',
  autoStartListening: true,
  autoSwitchBack: false,
  autoStopOnSilence: true,
  beamWidth: 4,
  enableParagraphs: true,
  hapticFeedback: true,
  idleUnloadSeconds: 60,
  onboardingCompleted: false,
  themeMode: 'system',
  preferredLanguages: [],
};

/** Keeps the old object when nothing changed, so frequent refreshes do not re-render the app. */
const keepIfSame =
  <T,>(next: T) =>
  (current: T): T =>
    JSON.stringify(current) === JSON.stringify(next) ? current : next;

interface AppStateValue {
  ready: boolean;
  settings: DictationSettings;
  setup: SetupStatus | null;
  /** The user's languages, including ones that are still downloading. */
  languages: Language[];
  installedFiles: string[];
  /** At least one language can be dictated right now. */
  canDictate: boolean;
  hasAutoDetect: boolean;
  downloads: Download[];
  /** Combined progress of the current downloads, 0 to 1. */
  downloadProgress: number;
  downloadError: string | null;
  refresh: () => Promise<void>;
  updateSettings: (patch: Partial<DictationSettings>) => Promise<void>;
  setLanguages: (keys: string[]) => Promise<void>;
  addLanguage: (language: Language) => Promise<void>;
  removeLanguage: (language: Language) => Promise<void>;
  selectLanguage: (language: Language | 'auto') => Promise<void>;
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
  const [settings, setSettings] = useState(DEFAULT_SETTINGS);
  const [setup, setSetup] = useState<SetupStatus | null>(null);
  const [models, setModels] = useState<InstalledModel[]>([]);
  const [downloads, setDownloads] = useState<Download[]>([]);
  const [finishedBytes, setFinishedBytes] = useState(0);
  const [downloadError, setDownloadError] = useState<string | null>(null);

  const refresh = useCallback(async () => {
    if (isNativeModuleAvailable) {
      const native = getNativeModule();
      try {
        const [nextSetup, nextModels, nextSettings] = await Promise.all([
          native.getSetupStatus(),
          native.getInstalledModels(),
          native.getSettings(),
        ]);
        setSetup(keepIfSame<SetupStatus | null>(nextSetup));
        setModels(keepIfSame(nextModels));
        setSettings(keepIfSame(nextSettings));
      } catch (error) {
        console.warn('Could not read the app state', error);
      }
    }
    setReady(true);
  }, []);

  useEffect(() => {
    // Permissions and keyboard settings change outside the app, so look again on every return.
    const subscription = NativeAppState.addEventListener('change', (state) => {
      if (state === 'active') refresh();
    });
    // eslint-disable-next-line react-hooks/set-state-in-effect -- initial load from native storage
    refresh();
    return () => subscription.remove();
  }, [refresh]);

  const updateSettings = useCallback(async (patch: Partial<DictationSettings>) => {
    setSettings((current) => ({ ...current, ...patch }));
    if (isNativeModuleAvailable) setSettings(await getNativeModule().updateSettings(patch));
  }, []);

  // Downloads run one at a time. The ref is the queue; the state mirrors it for rendering.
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
    const subscription = addTinyAsrListener<ModelDownloadProgressEvent>(
      'onModelDownloadProgress',
      ({ fileName, progress }) => patchDownload(fileName, { progress })
    );
    return () => subscription.remove();
  }, [patchDownload]);

  const runQueue = useCallback(async () => {
    if (working.current || !isNativeModuleAvailable) return;
    working.current = true;
    const native = getNativeModule();
    let next: Download | undefined;
    while ((next = queue.current.find((d) => d.status === 'queued'))) {
      const { file, gzFile, bytes } = next;
      patchDownload(file, { status: 'active', progress: 0 });
      try {
        await native.downloadModel(file, getDownloadUrl(gzFile), bytes);
        setFinishedBytes((total) => total + bytes);
        setModels(await native.getInstalledModels());
        publish(queue.current.filter((d) => d.file !== file));
      } catch (error) {
        // Cancelled downloads have already left the queue, so this leaves them alone.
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

  const downloadFor = useCallback(
    (keys: string[]) => {
      const installed = models.map((m) => m.fileName);
      const running = queue.current.filter((d) => d.status !== 'failed');
      const added = missingDownloads(keys, installed)
        .filter((item) => !running.some((d) => d.file === item.file))
        .map((item): Download => ({ ...item, status: 'queued', progress: 0 }));
      setDownloadError(null);
      publish([...running, ...added]);
      runQueue();
    },
    [models, publish, runQueue]
  );

  const installedFiles = useMemo(() => models.map((m) => m.fileName), [models]);
  const languages = useMemo(
    () => resolveUserLanguages(installedFiles, settings.preferredLanguages),
    [installedFiles, settings.preferredLanguages]
  );

  /** Drops downloads and files of packs that none of the remaining languages use. */
  const releasePacks = useCallback(
    async (packs: string[], remaining: Language[]) => {
      const native = getNativeModule();
      const unused = packs.filter((pack) => !remaining.some((l) => l.packFile === pack));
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
      const selected = next.some(
        (l) => l.code === settings.activeLanguage && l.packFile === settings.activePackFile
      );
      if (!selected && next.length > 0) {
        patch.activeLanguage = 'auto';
        patch.activePackFile = next[0].packFile;
      }
      if (isNativeModuleAvailable) {
        await releasePacks([...new Set(languages.map((l) => l.packFile))], next);
      }
      await updateSettings(patch);
      await refresh();
    },
    [languages, refresh, releasePacks, settings, updateSettings]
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
    async (language: Language | 'auto') => {
      if (language !== 'auto') {
        await updateSettings({ activeLanguage: language.code, activePackFile: language.packFile });
        return;
      }
      await updateSettings({ activeLanguage: 'auto' });
      if (languages.length > 1) downloadFor(languages.map((l) => l.key));
    },
    [downloadFor, languages, updateSettings]
  );

  const resumeDownloads = useCallback(
    () => downloadFor(languages.map((l) => l.key)),
    [downloadFor, languages]
  );

  const pendingBytes = downloads.reduce((sum, d) => sum + d.bytes, 0);
  const loadedBytes = downloads.reduce((sum, d) => sum + d.bytes * d.progress, finishedBytes);
  const downloadProgress =
    downloads.length > 0 ? loadedBytes / (pendingBytes + finishedBytes) : 1;

  const value = useMemo<AppStateValue>(
    () => ({
      ready,
      settings,
      setup,
      languages,
      installedFiles,
      canDictate:
        installedFiles.includes(VAD_FILE) && installedFiles.some((f) => f.endsWith('.tzf')),
      hasAutoDetect: installedFiles.includes(LID_FILE),
      downloads,
      downloadProgress,
      downloadError,
      refresh,
      updateSettings,
      setLanguages,
      addLanguage,
      removeLanguage,
      selectLanguage,
      resumeDownloads,
    }),
    [
      ready, settings, setup, languages, installedFiles, downloads, downloadProgress, downloadError,
      refresh, updateSettings, setLanguages, addLanguage, removeLanguage, selectLanguage,
      resumeDownloads,
    ]
  );

  return <AppStateContext value={value}>{children}</AppStateContext>;
}
