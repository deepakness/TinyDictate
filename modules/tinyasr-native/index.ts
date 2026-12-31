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

export interface FileTranscriptionProgressEvent {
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
  showInputMethodPicker(): boolean;
  openVoiceInputSettings(): boolean;
  openAppSettings(): boolean;
  /** BCP 47 tags of the device languages, most preferred first. */
  getDeviceLanguages(): string[];
  getInstalledModels(): Promise<InstalledModel[]>;
  getInstalledSherpaModels(): Promise<InstalledModel[]>;
  getPartialSherpaModels(): Promise<InstalledModel[]>;
  downloadModel(fileName: string, url: string, expectedBytes: number): Promise<InstalledModel>;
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
  startFileTranscription(
    uri: string,
    engineId?: string | null,
    language?: string | null,
    packFile?: string | null
  ): boolean;
  cancelFileTranscription(): boolean;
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
