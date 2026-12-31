import {
  addTinyAsrListener,
  getNativeModule,
  isNativeModuleAvailable,
  type AudioFileMetadata,
  type FileTranscriptSegment,
  type FileTranscriptionProgressEvent,
} from '@native';
import { router, useLocalSearchParams } from 'expo-router';
import { memo, useCallback, useEffect, useMemo, useState } from 'react';
import { FlatList, Pressable, ScrollView, Share, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Icon, type IconName } from '@/components/Icon';
import { Button, ProgressBar } from '@/components/ui';
import { ALL_ASR_MODELS, findAsrModel } from '@/data/extraModels';
import { languageLabel } from '@/data/languages';
import { formatBytes } from '@/data/modelCatalog';
import { requestNotifications } from '@/data/permissions';
import {
  formatDuration,
  formatEta,
  formatSegmentsAsSrt,
  formatSegmentsWithTimestamps,
  joinSegmentsAsText,
} from '@/data/subtitles';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

interface ProgressSummary {
  state: 'running' | 'done' | 'cancelled' | 'error';
  fileName: string;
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
}

export default function TranscribeScreen() {
  const { uri: sharedUri } = useLocalSearchParams<{ uri?: string }>();
  const { colors } = useTheme();
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const { settings, languages, installedFiles, installedSherpaIds } = useAppState();

  // Read any active/completed native job synchronously once on mount so leaving the screen or
  // reloading JS restores live progress, Cancel button, and all transcribed segments with zero flicker.
  const [initialSnap] = useState(() => {
    if (!isNativeModuleAvailable) return null;
    const snap = getNativeModule().getFileTranscriptionState();
    if (!snap) return null;
    if (sharedUri && snap.state !== 'running' && snap.uri !== sharedUri) return null;
    return snap;
  });

  const [file, setFile] = useState<AudioFileMetadata | null>(() =>
    initialSnap
      ? {
          uri: initialSnap.uri,
          displayName: initialSnap.fileName,
          sizeBytes: initialSnap.sizeBytes,
          durationSeconds: initialSnap.totalSeconds,
          mimeType: '',
        }
      : null
  );
  const [selectedEngine, setSelectedEngine] = useState<string>(() =>
    initialSnap?.engineUsed
      ? initialSnap.engineUsed
      : settings.fileEngine !== 'auto'
        ? settings.fileEngine
        : settings.activeEngine
  );
  const [selectedLang, setSelectedLang] = useState<string>(settings.activeLanguage);
  const [selectedPack, setSelectedPack] = useState<string>(settings.activePackFile);
  const [progress, setProgress] = useState<ProgressSummary | null>(() =>
    initialSnap
      ? {
          state: initialSnap.state,
          fileName: initialSnap.fileName,
          progress: initialSnap.progress,
          decodedSeconds: initialSnap.decodedSeconds,
          totalSeconds: initialSnap.totalSeconds,
          etaSeconds: initialSnap.etaSeconds,
          speedX: initialSnap.speedX,
          wordsPerSecond: initialSnap.wordsPerSecond,
          wordCount: initialSnap.wordCount,
          detectedLanguage: initialSnap.detectedLanguage,
          engineUsed: initialSnap.engineUsed,
          error: initialSnap.error,
        }
      : null
  );
  const [segments, setSegments] = useState<FileTranscriptSegment[]>(
    () => initialSnap?.segments ?? []
  );
  const [showTimestamps, setShowTimestamps] = useState(false);
  const [copied, setCopied] = useState(false);
  const [error, setError] = useState<string | null>(() =>
    initialSnap?.state === 'error' && initialSnap.error ? initialSnap.error : null
  );

  const isRunning = progress?.state === 'running';

  const installedEngines = useMemo(
    () =>
      ALL_ASR_MODELS.filter(
        (m) => m.backend === 'tinyasr' || installedSherpaIds.includes(m.id)
      ),
    [installedSherpaIds]
  );

  const installedLanguages = useMemo(
    () => languages.filter((l) => installedFiles.includes(l.packFile)),
    [installedFiles, languages]
  );

  useEffect(() => {
    if (!copied) return;
    const t = setTimeout(() => setCopied(false), 1600);
    return () => clearTimeout(t);
  }, [copied]);

  useEffect(() => {
    const sub = addTinyAsrListener<FileTranscriptionProgressEvent>(
      'onFileTranscriptionProgress',
      (event) => {
        setProgress({
          state: event.state,
          fileName: event.fileName,
          progress: event.progress,
          decodedSeconds: event.decodedSeconds,
          totalSeconds: event.totalSeconds,
          etaSeconds: event.etaSeconds,
          speedX: event.speedX,
          wordsPerSecond: event.wordsPerSecond,
          wordCount: event.wordCount,
          detectedLanguage: event.detectedLanguage,
          engineUsed: event.engineUsed,
          error: event.error,
        });
        if (event.state === 'running') {
          setError(null);
        } else if (event.state === 'error' && event.error) {
          setError(event.error);
        }
        if (event.newSegments.length > 0) {
          setSegments((prev) =>
            event.totalSegments === event.newSegments.length
              ? event.newSegments
              : [...prev, ...event.newSegments]
          );
        }
      }
    );
    return () => sub.remove();
  }, []);

  // Auto-load audio file shared from WhatsApp, Telegram, Voice Recorder, or Files (unless another job is running)
  useEffect(() => {
    if (!sharedUri || !isNativeModuleAvailable) return;
    let active = true;
    const snap = getNativeModule().getFileTranscriptionState();
    if (snap && snap.state === 'running' && snap.uri !== sharedUri) {
      Promise.resolve().then(() => {
        if (active) {
          setError(
            'Another audio file is currently transcribing. Wait for it to finish or cancel it first.'
          );
        }
      });
      return () => {
        active = false;
      };
    }
    if (snap && snap.uri === sharedUri) return;

    getNativeModule()
      .inspectAudioFile(sharedUri)
      .then((meta) => {
        if (active) {
          setFile(meta);
          setProgress(null);
          setSegments([]);
          setError(null);
        }
      })
      .catch((err) => {
        if (active) setError(err instanceof Error ? err.message : 'Could not read audio file.');
      });
    return () => {
      active = false;
    };
  }, [sharedUri]);

  const pickFile = useCallback(async () => {
    if (!isNativeModuleAvailable) return;
    setError(null);
    try {
      const picked = await getNativeModule().pickAudioFile();
      if (picked) {
        getNativeModule().clearFileTranscriptionState();
        setFile(picked);
        setProgress(null);
        setSegments([]);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not pick audio file.');
    }
  }, []);

  const startTranscription = useCallback(async () => {
    if (!file || !isNativeModuleAvailable) return;
    setError(null);
    // Ask for Android 13+ notification permission once so background progress & Cancel show up
    await requestNotifications();
    setSegments([]);
    setProgress({
      state: 'running',
      fileName: file.displayName,
      progress: 0,
      decodedSeconds: 0,
      totalSeconds: file.durationSeconds,
      etaSeconds: -1,
      speedX: 0,
      wordsPerSecond: 0,
      wordCount: 0,
      detectedLanguage: '',
      engineUsed: selectedEngine,
      error: '',
    });
    try {
      getNativeModule().startFileTranscription(
        file.uri,
        selectedEngine,
        selectedLang,
        selectedPack
      );
    } catch (err) {
      setProgress(null);
      setError(err instanceof Error ? err.message : 'Could not start transcription.');
    }
  }, [file, selectedEngine, selectedLang, selectedPack]);

  const cancelTranscription = useCallback(() => {
    if (!isNativeModuleAvailable) return;
    getNativeModule().cancelFileTranscription();
  }, []);

  const buildExportText = useCallback(
    () => (showTimestamps ? formatSegmentsWithTimestamps(segments) : joinSegmentsAsText(segments)),
    [segments, showTimestamps]
  );

  const hasTranscript = segments.length > 0;
  const activeModelMeta = findAsrModel(progress?.engineUsed || selectedEngine);

  const renderSegment = useCallback(
    ({ item }: { item: FileTranscriptSegment }) => (
      <SegmentRow segment={item} showTimestamp={showTimestamps} />
    ),
    [showTimestamps]
  );

  const header = (
    <View style={styles.headerStack}>
      <View style={styles.card}>
        <View style={styles.fileRow}>
          <View style={styles.fileIcon}>
            <Icon name="musical-notes-outline" size={24} color={colors.accent} />
          </View>
          <View style={styles.flex}>
            <Text numberOfLines={1} style={styles.fileTitle}>
              {file ? file.displayName : 'Choose an audio file'}
            </Text>
            <Text style={styles.fileSub}>
              {file
                ? [
                    file.durationSeconds > 0 ? formatDuration(file.durationSeconds) : null,
                    file.sizeBytes > 0 ? formatBytes(file.sizeBytes) : null,
                    'No size limit · 100% offline',
                  ]
                    .filter(Boolean)
                    .join(' · ')
                : 'MP3, M4A, OGG/Opus (WhatsApp notes), WAV, FLAC, MP4'}
            </Text>
          </View>
        </View>
        <Button
          disabled={isRunning}
          label={file ? 'Choose another file' : 'Select audio file'}
          variant={file ? 'quiet' : 'primary'}
          onPress={pickFile}
        />
      </View>

      <View style={styles.card}>
        <View style={styles.rowHeader}>
          <Text style={styles.sectionLabel}>Speech model</Text>
          <Pressable onPress={() => router.push('/models')}>
            <Text style={styles.link}>Get more models</Text>
          </Pressable>
        </View>
        <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.chips}>
          {installedEngines.map((model) => {
            const active = selectedEngine === model.id;
            return (
              <Pressable
                key={model.id}
                disabled={isRunning}
                onPress={() => setSelectedEngine(model.id)}
                style={[styles.chip, active && styles.chipActive]}
              >
                <Text style={[styles.chipText, active && styles.chipTextActive]}>{model.name}</Text>
              </Pressable>
            );
          })}
        </ScrollView>

        <Text style={styles.sectionLabel}>Language</Text>
        <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.chips}>
          <Pressable
            disabled={isRunning}
            onPress={() => setSelectedLang('auto')}
            style={[styles.chip, selectedLang === 'auto' && styles.chipActive]}
          >
            <Text style={[styles.chipText, selectedLang === 'auto' && styles.chipTextActive]}>
              Auto-detect
            </Text>
          </Pressable>
          {installedLanguages.map((lang) => {
            const active = selectedLang === lang.code && selectedPack === lang.packFile;
            return (
              <Pressable
                key={lang.key}
                disabled={isRunning}
                onPress={() => {
                  setSelectedLang(lang.code);
                  setSelectedPack(lang.packFile);
                }}
                style={[styles.chip, active && styles.chipActive]}
              >
                <Text style={[styles.chipText, active && styles.chipTextActive]}>{lang.label}</Text>
              </Pressable>
            );
          })}
        </ScrollView>

        {file ? (
          isRunning ? (
            <Button label="Cancel transcription" variant="quiet" onPress={cancelTranscription} />
          ) : (
            <Button label="Transcribe offline" onPress={startTranscription} />
          )
        ) : null}
      </View>

      {progress ? (
        <View style={styles.card}>
          <View style={styles.rowHeader}>
            <Text style={styles.sectionLabel}>
              {progress.state === 'running'
                ? `Transcribing… ${Math.round(progress.progress * 100)}%`
                : progress.state === 'done'
                  ? 'Finished'
                  : progress.state === 'cancelled'
                    ? 'Cancelled'
                    : 'Stopped with error'}
            </Text>
            {progress.detectedLanguage ? (
              <Text style={styles.langPill}>{languageLabel(progress.detectedLanguage)}</Text>
            ) : null}
          </View>

          <ProgressBar value={progress.progress} />

          <View style={styles.statsRow}>
            <Stat
              label="Time left"
              value={progress.state === 'done' ? 'Done' : formatEta(progress.etaSeconds)}
            />
            <Stat
              label="Speed"
              value={
                progress.wordsPerSecond > 0
                  ? `${progress.wordsPerSecond.toFixed(1)} words/s`
                  : progress.speedX > 0
                    ? `${progress.speedX.toFixed(1)}× RT`
                    : 'Starting…'
              }
            />
            <Stat
              label="Audio"
              value={
                progress.totalSeconds > 0
                  ? `${formatDuration(progress.decodedSeconds)} / ${formatDuration(progress.totalSeconds)}`
                  : formatDuration(progress.decodedSeconds)
              }
            />
          </View>
          {activeModelMeta ? (
            <Text style={styles.engineFoot}>
              {activeModelMeta.name}
              {progress.speedX > 0 ? ` · ${progress.speedX.toFixed(1)}× real-time` : ''}
              {progress.wordCount > 0 ? ` · ${progress.wordCount} words` : ''}
            </Text>
          ) : null}
        </View>
      ) : null}

      {error ? <Text style={styles.error}>{error}</Text> : null}

      {hasTranscript ? (
        <View style={styles.transcriptHeader}>
          <Text style={styles.sectionLabel}>Transcript ({segments.length} segments)</Text>
          <Pressable onPress={() => setShowTimestamps((v) => !v)}>
            <Text style={styles.link}>
              {showTimestamps ? 'Hide timestamps' : 'Show timestamps'}
            </Text>
          </Pressable>
        </View>
      ) : null}
    </View>
  );

  const footer = hasTranscript ? (
    <View style={styles.exportCard}>
      <View style={styles.exportRow}>
        <ActionPill
          icon={copied ? 'checkmark' : 'copy-outline'}
          label={copied ? 'Copied' : 'Copy'}
          onPress={() => {
            getNativeModule().copyToClipboard(buildExportText());
            setCopied(true);
          }}
        />
        <ActionPill
          icon="share-outline"
          label="Share"
          onPress={() => Share.share({ message: buildExportText() })}
        />
        <ActionPill
          icon="code-slash-outline"
          label="Share SRT"
          onPress={() =>
            Share.share({
              title: `${file?.displayName ?? 'transcript'}.srt`,
              message: formatSegmentsAsSrt(segments),
            })
          }
        />
      </View>
    </View>
  ) : undefined;

  return (
    <FlatList
      contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 28 }]}
      data={segments}
      initialNumToRender={20}
      keyExtractor={(item, idx) => `${idx}-${item.start.toFixed(2)}`}
      ListFooterComponent={footer}
      ListHeaderComponent={header}
      maxToRenderPerBatch={20}
      removeClippedSubviews
      renderItem={renderSegment}
      windowSize={7}
    />
  );
}

const SegmentRow = memo(function SegmentRow({
  segment,
  showTimestamp,
}: {
  segment: FileTranscriptSegment;
  showTimestamp: boolean;
}) {
  const styles = useStyles();
  return (
    <View style={styles.segmentItem}>
      {showTimestamp ? (
        <Text style={styles.segmentTime}>[{formatDuration(segment.start)}]</Text>
      ) : null}
      <Text selectable style={styles.transcript}>
        {segment.text}
      </Text>
    </View>
  );
});

function Stat({ label, value }: { label: string; value: string }) {
  const styles = useStyles();
  return (
    <View style={styles.stat}>
      <Text style={styles.statValue}>{value}</Text>
      <Text style={styles.statLabel}>{label}</Text>
    </View>
  );
}

function ActionPill({
  icon,
  label,
  onPress,
}: {
  icon: IconName;
  label: string;
  onPress: () => void;
}) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <Pressable
      accessibilityRole="button"
      android_ripple={{ color: colors.ripple }}
      onPress={onPress}
      style={styles.actionPill}
    >
      <Icon name={icon} size={17} color={colors.text} />
      <Text style={styles.actionText}>{label}</Text>
    </Pressable>
  );
}

const useStyles = makeStyles((c) => ({
  flex: { flex: 1 },
  content: { padding: 16 },
  headerStack: { gap: 16, marginBottom: 4 },
  card: { backgroundColor: c.surface, borderRadius: 18, padding: 16, gap: 12 },
  fileRow: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  fileIcon: {
    width: 46,
    height: 46,
    borderRadius: 14,
    backgroundColor: c.accentSoft,
    alignItems: 'center',
    justifyContent: 'center',
  },
  fileTitle: { color: c.text, fontSize: 16, fontWeight: '600' },
  fileSub: { color: c.textMuted, fontSize: 13, lineHeight: 18 },
  rowHeader: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  sectionLabel: { color: c.textMuted, fontSize: 13, fontWeight: '600' },
  link: { color: c.accent, fontSize: 13, fontWeight: '600' },
  chips: { gap: 8 },
  chip: {
    height: 36,
    paddingHorizontal: 14,
    borderRadius: 18,
    backgroundColor: c.sunken,
    alignItems: 'center',
    justifyContent: 'center',
  },
  chipActive: { backgroundColor: c.accent },
  chipText: { color: c.textMuted, fontSize: 14, fontWeight: '500' },
  chipTextActive: { color: c.onAccent },
  langPill: {
    color: c.accent,
    backgroundColor: c.accentSoft,
    paddingHorizontal: 10,
    paddingVertical: 3,
    borderRadius: 10,
    fontSize: 12,
    fontWeight: '600',
  },
  statsRow: { flexDirection: 'row', gap: 8 },
  stat: {
    flex: 1,
    backgroundColor: c.sunken,
    borderRadius: 12,
    paddingVertical: 8,
    paddingHorizontal: 10,
    gap: 2,
  },
  statValue: { color: c.text, fontSize: 13, fontWeight: '600' },
  statLabel: { color: c.textMuted, fontSize: 11 },
  engineFoot: { color: c.textMuted, fontSize: 12 },
  transcriptHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    backgroundColor: c.surface,
    borderTopLeftRadius: 18,
    borderTopRightRadius: 18,
    paddingHorizontal: 16,
    paddingTop: 14,
    paddingBottom: 8,
  },
  segmentItem: {
    backgroundColor: c.surface,
    paddingHorizontal: 16,
    paddingVertical: 4,
    gap: 2,
  },
  segmentTime: { color: c.textMuted, fontSize: 12, fontWeight: '500' },
  transcript: { color: c.text, fontSize: 17, lineHeight: 25 },
  exportCard: {
    backgroundColor: c.surface,
    borderBottomLeftRadius: 18,
    borderBottomRightRadius: 18,
    paddingHorizontal: 16,
    paddingTop: 12,
    paddingBottom: 16,
  },
  exportRow: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  actionPill: {
    height: 40,
    paddingHorizontal: 14,
    borderRadius: 20,
    backgroundColor: c.sunken,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
  },
  actionText: { color: c.text, fontSize: 14, fontWeight: '500' },
  error: {
    color: c.danger,
    backgroundColor: c.dangerSoft,
    borderRadius: 14,
    padding: 14,
    fontSize: 14,
    lineHeight: 20,
  },
}));
