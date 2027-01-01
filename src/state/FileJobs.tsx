import {
  addTinyAsrListener,
  getNativeModule,
  isNativeModuleAvailable,
  type FileTranscriptSegment,
  type FileTranscriptionProgressEvent,
  type FileTranscriptionSnapshot,
  type SharedAudioEvent,
  type TranscriptInfo,
} from '@native';
import { router } from 'expo-router';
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
import { Alert, AppState } from 'react-native';

import { requestNotifications } from '@/data/permissions';
import { useAppState } from '@/state/AppState';

/** How a file is transcribed. `engine` and `language` can be "auto". */
export interface FileChoices {
  engine: string;
  language: string;
  packFile: string | null;
}

export interface FileJob {
  id: string;
  uri: string;
  fileName: string;
  state: FileTranscriptionProgressEvent['state'];
  saved: boolean;
  progress: number;
  totalSeconds: number;
  etaSeconds: number;
  wordsPerSecond: number;
  engineUsed: string;
  error: string;
  choices: FileChoices;
}

interface FileJobsValue {
  /** The file being transcribed, or the last one if it failed or had no speech. */
  job: FileJob | null;
  segments: FileTranscriptSegment[];
  transcripts: TranscriptInfo[];
  pickFile: () => Promise<void>;
  /** Stops the current job and starts the same file again. */
  restart: (choices: FileChoices) => void;
  cancel: () => void;
  dismiss: () => void;
  deleteTranscript: (id: string) => Promise<void>;
}

const DEFAULT_CHOICES: FileChoices = { engine: 'auto', language: 'auto', packFile: null };

const FileJobsContext = createContext<FileJobsValue | null>(null);

export function useFileJobs(): FileJobsValue {
  const value = useContext(FileJobsContext);
  if (!value) throw new Error('useFileJobs must be used inside FileJobsProvider');
  return value;
}

/** Files are transcribed natively and keep going without the screen; this mirrors the current one. */
export function FileJobsProvider({ children }: { children: ReactNode }) {
  const { ready, canDictate, settings } = useAppState();
  const [snapshot] = useState(readSnapshot);
  const [job, setJobState] = useState<FileJob | null>(() => snapshot && jobFromSnapshot(snapshot));
  const [segments, setSegments] = useState<FileTranscriptSegment[]>(snapshot?.segments ?? []);
  const [transcripts, setTranscripts] = useState<TranscriptInfo[]>([]);
  // Events arrive between renders, so the current job is also kept where they can read it.
  const jobRef = useRef(job);
  const setJob = useCallback((next: FileJob | null) => {
    jobRef.current = next;
    setJobState(next);
  }, []);

  const refreshTranscripts = useCallback(async () => {
    if (!isNativeModuleAvailable) return;
    try {
      setTranscripts(await getNativeModule().listTranscripts());
    } catch (error) {
      console.warn('Could not read the transcripts', error);
    }
  }, []);

  useEffect(() => {
    const subscription = addTinyAsrListener<FileTranscriptionProgressEvent>(
      'onFileTranscriptionProgress',
      (event) => {
        if (event.state !== 'running') refreshTranscripts();
        const current = jobRef.current;
        // A cancelled job still reports its end after the next one has started.
        if (!current || current.id !== event.jobId) return;
        if (event.state === 'cancelled') {
          // From the notification, or Android's time limit. Any text is in the list of transcripts.
          setJob(null);
          setSegments([]);
          return;
        }
        setJob({
          ...current,
          state: event.state,
          saved: event.saved,
          // The name is not known until the file has been opened.
          fileName: event.state === 'error' && event.progress === 0 ? current.fileName : event.fileName,
          progress: event.progress,
          totalSeconds: event.totalSeconds,
          etaSeconds: event.etaSeconds,
          wordsPerSecond: event.wordsPerSecond,
          engineUsed: event.engineUsed,
          error: event.error,
        });
        if (event.newSegments.length > 0) {
          setSegments((shown) => {
            if (shown.length + event.newSegments.length === event.totalSegments) {
              return [...shown, ...event.newSegments];
            }
            // An update was missed or counted twice, so take the full text.
            const full = getNativeModule().getFileTranscriptionState();
            return full?.jobId === event.jobId ? full.segments : shown;
          });
        }
      }
    );
    // eslint-disable-next-line react-hooks/set-state-in-effect -- initial load from native storage
    refreshTranscripts();
    return () => subscription.remove();
  }, [refreshTranscripts, setJob]);

  const start = useCallback(
    (uri: string, fileName: string, choices: FileChoices): boolean => {
      try {
        const id = getNativeModule().startFileTranscription(
          uri,
          choices.engine,
          choices.language,
          choices.packFile
        );
        setSegments([]);
        setJob({
          id,
          uri,
          fileName,
          state: 'running',
          saved: false,
          progress: 0,
          totalSeconds: 0,
          etaSeconds: -1,
          wordsPerSecond: 0,
          engineUsed: '',
          error: '',
          choices,
        });
        return true;
      } catch (error) {
        Alert.alert('Could not start', messageOf(error, 'Try again in a moment.'));
        return false;
      }
    },
    [setJob]
  );

  /** One file at a time, and only once there is a language to transcribe with. */
  const canStart = useCallback(() => {
    if (jobRef.current?.state === 'running') {
      Alert.alert(
        'One file at a time',
        'Another audio file is still being transcribed. Wait for it to finish, or cancel it first.',
        [{ text: 'OK' }]
      );
      return false;
    }
    if (!canDictate) {
      Alert.alert(
        'Add a language first',
        'TinyDictate needs at least one downloaded language to transcribe audio.',
        [{ text: 'OK' }]
      );
      return false;
    }
    return true;
  }, [canDictate]);

  const pickFile = useCallback(async () => {
    if (!isNativeModuleAvailable || !canStart()) return;
    try {
      const picked = await getNativeModule().pickAudioFile();
      if (!picked || !start(picked.uri, picked.displayName, DEFAULT_CHOICES)) return;
      router.push('/transcribing');
      await requestNotifications();
    } catch (error) {
      Alert.alert('Could not open the file', messageOf(error, 'Try another one.'));
    }
  }, [canStart, start]);

  // An audio file shared from another app starts right away.
  const { onboardingCompleted } = settings;
  useEffect(() => {
    if (!ready || !isNativeModuleAvailable) return;
    const openShared = async () => {
      const uri = getNativeModule().consumePendingSharedAudio();
      if (!uri) return;
      if (!canStart()) {
        if (onboardingCompleted) router.dismissTo(canDictate ? '/files' : '/languages');
        return;
      }
      let name = 'Shared audio';
      try {
        name = (await getNativeModule().inspectAudioFile(uri)).displayName || name;
      } catch {
        // Transcribing reports what is wrong with the file.
      }
      if (!start(uri, name, DEFAULT_CHOICES)) return;
      router.dismissTo('/files');
      router.push('/transcribing');
      await requestNotifications();
    };
    openShared();
    const subscriptions = [
      addTinyAsrListener<SharedAudioEvent>('onSharedAudioReceived', openShared),
      AppState.addEventListener('change', (state) => {
        if (state === 'active') openShared();
      }),
    ];
    return () => subscriptions.forEach((s) => s.remove());
  }, [canDictate, canStart, onboardingCompleted, ready, start]);

  const restart = useCallback(
    (choices: FileChoices) => {
      const current = jobRef.current;
      if (!current) return;
      if (current.state === 'running') getNativeModule().cancelFileTranscription(true);
      start(current.uri, current.fileName, choices);
    },
    [start]
  );

  const dismiss = useCallback(() => {
    if (isNativeModuleAvailable) getNativeModule().clearFileTranscriptionState();
    setJob(null);
    setSegments([]);
  }, [setJob]);

  const cancel = useCallback(() => {
    getNativeModule().cancelFileTranscription(false);
    setJob(null);
    setSegments([]);
  }, [setJob]);

  const deleteTranscript = useCallback(
    async (id: string) => {
      await getNativeModule().deleteTranscript(id);
      await refreshTranscripts();
    },
    [refreshTranscripts]
  );

  const value = useMemo<FileJobsValue>(
    () => ({ job, segments, transcripts, pickFile, restart, cancel, dismiss, deleteTranscript }),
    [job, segments, transcripts, pickFile, restart, cancel, dismiss, deleteTranscript]
  );
  return <FileJobsContext value={value}>{children}</FileJobsContext>;
}

/** The native job when the app was reopened while it ran, or after it failed. */
function readSnapshot(): FileTranscriptionSnapshot | null {
  if (!isNativeModuleAvailable) return null;
  const snapshot = getNativeModule().getFileTranscriptionState();
  if (!snapshot || snapshot.state === 'cancelled') return null;
  if (snapshot.state === 'done' && snapshot.segments.length > 0) return null;
  return snapshot;
}

function jobFromSnapshot(snapshot: FileTranscriptionSnapshot): FileJob {
  return {
    id: snapshot.jobId,
    uri: snapshot.uri,
    fileName: snapshot.fileName,
    state: snapshot.state,
    saved: false,
    progress: snapshot.progress,
    totalSeconds: snapshot.totalSeconds,
    etaSeconds: snapshot.etaSeconds,
    wordsPerSecond: snapshot.wordsPerSecond,
    engineUsed: snapshot.engineUsed,
    error: snapshot.error,
    choices: DEFAULT_CHOICES,
  };
}

const messageOf = (error: unknown, fallback: string) =>
  error instanceof Error && error.message ? error.message : fallback;
