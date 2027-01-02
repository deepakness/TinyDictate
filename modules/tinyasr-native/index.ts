import {
  requireOptionalNativeModule,
  type EventSubscription,
} from 'expo-modules-core';

export interface EngineInfo {
  nativeLoaded: boolean;
  version: number;
  bigCores: number;
  deviceRamGb: number;
  activeEngine: string;
  loadedPackFile: string | null;
  loadedLanguages: string[];
  chunkMs: number;
  isListening: boolean;
  error: string | null;
  supportedAbis: string[];
}

export interface SetupStatus {
  micGranted: boolean;
  imeEnabled: boolean;
  imeSelected: boolean;
  recognitionServiceSelected: boolean;
  /** Unavailable before Android 13 and in the Google Play build. */
  floatingButton: 'unavailable' | 'off' | 'on';
  hasVad: boolean;
  hasPara: boolean;
  hasLid: boolean;
  hasActivePack: boolean;
  activePackFile: string;
  activeLanguage: string;
  activeEngine: string;
  extractedAssets: string[];
}

export interface InstalledModel {
  fileName: string;
  sizeBytes: number;
  path: string;
  /** A newer version can be downloaded. Only set for TinyASR models. */
  outdated?: boolean;
}

export type ThemeMode = 'system' | 'light' | 'dark';

export interface DictationSettings {
  activePackFile: string;
  activeLanguage: string;
  activeEngine: string;
  fileEngine: string;
  autoStartListening: boolean;
  autoSwitchBack: boolean;
  autoStopOnSilence: boolean;
  autoSwitchLanguageMidDictation: boolean;
  beamWidth: number;
  enableParagraphs: boolean;
  hapticFeedback: boolean;
  idleUnloadSeconds: number;
  onboardingCompleted: boolean;
  themeMode: ThemeMode;
  preferredLanguages: string[];
  lastDetectedLanguage: string;
  customWords: string;
  /** Writes Hindi in Latin letters. */
  hinglish: boolean;
  /** The person agreed to what the floating button may access. It stays away until then. */
  floatingButtonAgreed: boolean;
}

export interface DictationDeltaEvent {
  newlyCommittedText: string;
  replacedAllCommittedText: string | null;
  currentPartialText: string;
  fullText: string;
  endOfTurnDetected: boolean;
  endOfTurnProbability: number;
}

export interface DictationStatusEvent {
  status: 'idle' | 'loading' | 'detecting' | 'listening' | 'finalizing';
  detail: string;
}

export interface DictationFinalizedEvent {
  fullText: string;
  reason: string;
}

export interface DictationAudioLevelEvent {
  level: number;
}

export interface DictationErrorEvent {
  message: string;
}

export interface ModelDownloadProgressEvent {
  fileName: string;
  downloadedBytes: number;
  totalBytes: number;
  progress: number;
}

export interface SherpaDownloadProgressEvent {
  modelId: string;
  downloadedBytes: number;
  totalBytes: number;
  progress: number;
}

export interface AudioFileMetadata {
  uri: string;
  displayName: string;
  sizeBytes: number;
  durationSeconds: number;
  mimeType: string;
}

export interface FileTranscriptSegment {
  start: number;
  end: number;
  text: string;
  language: string;
}

/** A transcript kept on the phone until the user deletes it. */
export interface TranscriptInfo {
  id: string;
  fileName: string;
  /** Milliseconds since 1970. */
  createdAt: number;
  durationSeconds: number;
  /** Language codes, the one with the most text first. */
  languages: string[];
  engineUsed: string;
  /** False when the file was cancelled or failed part of the way through. */
  complete: boolean;
}

export interface Transcript extends TranscriptInfo {
  segments: FileTranscriptSegment[];
}

export interface FileTranscriptionProgressEvent {
  jobId: string;
  /** The text is saved as the transcript with this job's id. */
  saved: boolean;
  state: 'running' | 'done' | 'cancelled' | 'error';
  uri: string;
  fileName: string;
  sizeBytes: number;
  progress: number;
  decodedSeconds: number;
  totalSeconds: number;
  etaSeconds: number;
  speedX: number;
  wordsPerSecond: number;
  wordCount: number;
  detectedLanguage: string;
  engineUsed: string;
  error: string;
  totalSegments: number;
  newSegments: FileTranscriptSegment[];
}

export interface FileTranscriptionSnapshot {
  jobId: string;
  state: 'running' | 'done' | 'cancelled' | 'error';
  uri: string;
  fileName: string;
  sizeBytes: number;
  progress: number;
  decodedSeconds: number;
  totalSeconds: number;
  etaSeconds: number;
  speedX: number;
  wordsPerSecond: number;
  wordCount: number;
  detectedLanguage: string;
  engineUsed: string;
  error: string;
  segments: FileTranscriptSegment[];
}

export interface SharedAudioEvent {
  uri: string;
}

interface TinyAsrNativeModuleInterface {
  getEngineInfo(): Promise<EngineInfo>;
  getSetupStatus(): Promise<SetupStatus>;
  copyToClipboard(text: string): boolean;
  openInputMethodSettings(): boolean;
  openFloatingButtonSettings(): boolean;
  turnOffFloatingButton(): boolean;
  showInputMethodPicker(): boolean;
  openVoiceInputSettings(): boolean;
  openAppSettings(): boolean;
  /** BCP 47 tags of the device languages, most preferred first. */
  getDeviceLanguages(): string[];
  getInstalledModels(): Promise<InstalledModel[]>;
  getInstalledSherpaModels(): Promise<InstalledModel[]>;
  getPartialSherpaModels(): Promise<InstalledModel[]>;
  downloadModel(fileName: string, expectedBytes: number): Promise<InstalledModel>;
  /** Whether the model loads. Also false while dictating or transcribing. */
  checkModel(fileName: string): Promise<boolean>;
  cancelDownload(fileName: string): boolean;
  deleteModel(fileName: string): Promise<boolean>;
  downloadSherpaModel(modelId: string): Promise<InstalledModel>;
  cancelSherpaDownload(modelId: string): boolean;
  deleteSherpaModel(modelId: string): Promise<boolean>;
  getSettings(): Promise<DictationSettings>;
  updateSettings(patch: Partial<DictationSettings>): Promise<DictationSettings>;
  warmUpModel(packFile?: string | null): Promise<string[]>;
  unloadModel(): boolean;
  startSandboxDictation(packFile?: string | null, language?: string | null): boolean;
  stopSandboxDictation(): boolean;
  cancelSandboxDictation(): boolean;
  pickAudioFile(): Promise<AudioFileMetadata | null>;
  inspectAudioFile(uri: string): Promise<AudioFileMetadata>;
  consumePendingSharedAudio(): string | null;
  getFileTranscriptionState(): FileTranscriptionSnapshot | null;
  clearFileTranscriptionState(): boolean;
  /** Returns the job's id. Right after a cancel, the new job waits for the old one to stop. */
  startFileTranscription(
    uri: string,
    engineId?: string | null,
    language?: string | null,
    packFile?: string | null
  ): string;
  /** Text recognized so far stays as an unfinished transcript, unless `discardText` is true. */
  cancelFileTranscription(discardText: boolean): boolean;
  listTranscripts(): Promise<TranscriptInfo[]>;
  getTranscript(id: string): Promise<Transcript | null>;
  deleteTranscript(id: string): Promise<boolean>;
  addListener<T>(eventName: string, listener: (event: T) => void): EventSubscription;
}

const nativeModule =
  requireOptionalNativeModule<TinyAsrNativeModuleInterface>('TinyAsrNative');

export const isNativeModuleAvailable = nativeModule !== null;

export function getNativeModule(): TinyAsrNativeModuleInterface {
  if (!nativeModule) {
    throw new Error(
      'TinyAsrNative module is not available. Build and run this app with an Android development build (npx expo run:android), not Expo Go.'
    );
  }
  return nativeModule;
}

export function addTinyAsrListener<T>(
  eventName:
    | 'onDictationStatus'
    | 'onDictationDelta'
    | 'onDictationFinalized'
    | 'onDictationAudioLevel'
    | 'onDictationError'
    | 'onModelDownloadProgress'
    | 'onSherpaDownloadProgress'
    | 'onFileTranscriptionProgress'
    | 'onSharedAudioReceived',
  listener: (event: T) => void
): EventSubscription {
  if (!nativeModule) {
    return { remove: () => {} } as EventSubscription;
  }
  return nativeModule.addListener<T>(eventName, listener);
}
