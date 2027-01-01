import type { FileTranscriptSegment } from '@native';
import { router, Stack, useIsFocused } from 'expo-router';
import { useEffect, useRef, useState } from 'react';
import { FlatList, Pressable, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { FileChoicesSheet } from '@/components/FileChoicesSheet';
import { SegmentRow } from '@/components/TranscriptParts';
import { Button, ProgressBar } from '@/components/ui';
import { languageLabel } from '@/data/languages';
import { engineLabel } from '@/data/quality';
import { fileTitle, formatEta, formatSpeed } from '@/data/subtitles';
import { useFileJobs } from '@/state/FileJobs';
import { makeStyles, useTheme } from '@/theme';

/** Follows the file being transcribed. Leaving this screen does not stop it. */
export default function TranscribingScreen() {
  const { colors } = useTheme();
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const focused = useIsFocused();
  const { job, segments, restart, cancel, dismiss } = useFileJobs();
  const [sheetOpen, setSheetOpen] = useState(false);
  const list = useRef<FlatList<FileTranscriptSegment>>(null);
  // New text scrolls into view unless the user has scrolled up to read.
  const following = useRef(true);

  const finishedId = job?.state === 'done' && job.saved ? job.id : null;
  useEffect(() => {
    if (focused && finishedId) {
      router.replace({ pathname: '/transcript', params: { id: finishedId } });
    }
  }, [finishedId, focused]);

  const leave = () => {
    if (router.canGoBack()) router.back();
    else router.dismissTo('/files');
  };

  if (!job) {
    return (
      <View style={styles.none}>
        <Stack.Screen options={{ title: '' }} />
        <Text style={styles.message}>No file is being transcribed.</Text>
        <Button label="See your files" variant="soft" onPress={() => router.dismissTo('/files')} />
      </View>
    );
  }

  const running = job.state === 'running';
  const { language } = job.choices;
  const speed = running ? formatSpeed(job.wordsPerSecond) : '';

  return (
    <View style={styles.screen}>
      <Stack.Screen options={{ title: fileTitle(job.fileName) }} />
      <View style={styles.card}>
        {running ? (
          <>
            <View style={styles.progressRow}>
              <Text style={styles.percent}>{Math.round(job.progress * 100)}%</Text>
              <Text style={styles.left}>{formatEta(job.etaSeconds)}</Text>
            </View>
            <ProgressBar value={job.progress} />
            {speed ? <Text style={styles.speed}>{speed}</Text> : null}
          </>
        ) : (
          <Text style={job.state === 'error' ? styles.error : styles.message}>
            {job.state === 'error'
              ? job.error || 'Something went wrong with this file.'
              : segments.length > 0
                ? 'Finished, but the transcript could not be saved. Your phone may be out of space.'
                : 'No speech was found in this file.'}
          </Text>
        )}
        <View style={styles.choices}>
          <Text style={styles.how}>
            {[
              language === 'auto' ? 'Auto' : languageLabel(language),
              job.engineUsed ? engineLabel(job.engineUsed) : null,
            ]
              .filter(Boolean)
              .join(' · ')}
          </Text>
          <Pressable
            accessibilityRole="button"
            android_ripple={{ color: colors.ripple }}
            onPress={() => setSheetOpen(true)}
            style={styles.change}
          >
            <Text style={styles.changeText}>{running ? 'Change' : 'Try differently'}</Text>
          </Pressable>
        </View>
      </View>

      <FlatList
        ref={list}
        contentContainerStyle={styles.segments}
        data={segments}
        initialNumToRender={20}
        keyExtractor={(_, index) => String(index)}
        onContentSizeChange={() => {
          if (running && following.current) list.current?.scrollToEnd({ animated: false });
        }}
        onScrollEndDrag={({ nativeEvent: e }) => {
          following.current =
            e.contentOffset.y + e.layoutMeasurement.height > e.contentSize.height - 80;
        }}
        renderItem={({ item }) => <SegmentRow segment={item} showTime />}
        style={styles.screen}
      />

      <View style={[styles.footer, { paddingBottom: insets.bottom + 12 }]}>
        {running ? (
          <>
            <Text style={styles.note}>
              You can leave this screen. It keeps going, and you get a notification when it’s done.
            </Text>
            <Button
              label="Cancel"
              variant="soft"
              onPress={() => {
                cancel();
                leave();
              }}
            />
          </>
        ) : (
          <Button
            label="Close"
            variant="soft"
            onPress={() => {
              dismiss();
              leave();
            }}
          />
        )}
      </View>

      <FileChoicesSheet
        open={sheetOpen}
        choices={job.choices}
        engineUsed={job.engineUsed}
        onClose={() => setSheetOpen(false)}
        onApply={(choices) => {
          setSheetOpen(false);
          following.current = true;
          restart(choices);
        }}
      />
    </View>
  );
}

const useStyles = makeStyles((c) => ({
  screen: { flex: 1 },
  none: { flex: 1, justifyContent: 'center', gap: 20, padding: 24 },
  message: { color: c.text, fontSize: 16, lineHeight: 23, textAlign: 'center' },
  card: {
    gap: 12,
    marginHorizontal: 16,
    marginTop: 8,
    paddingHorizontal: 16,
    paddingTop: 16,
    paddingBottom: 6,
    borderRadius: 18,
    backgroundColor: c.surface,
  },
  progressRow: { flexDirection: 'row', alignItems: 'baseline', justifyContent: 'space-between', gap: 12 },
  percent: { color: c.text, fontSize: 32, lineHeight: 38, fontWeight: '600', fontVariant: ['tabular-nums'] },
  left: { flexShrink: 1, color: c.textMuted, fontSize: 15 },
  speed: { color: c.textMuted, fontSize: 14, fontVariant: ['tabular-nums'] },
  choices: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 12 },
  how: { flexShrink: 1, color: c.textMuted, fontSize: 14 },
  change: { minHeight: 48, justifyContent: 'center', paddingHorizontal: 8, borderRadius: 12, overflow: 'hidden' },
  changeText: { color: c.accent, fontSize: 15, fontWeight: '500' },
  error: { color: c.danger, fontSize: 16, lineHeight: 23 },
  segments: { paddingHorizontal: 20, paddingVertical: 12 },
  footer: { gap: 12, paddingHorizontal: 16, paddingTop: 10 },
  note: { color: c.textMuted, fontSize: 14, lineHeight: 20, textAlign: 'center' },
}));
