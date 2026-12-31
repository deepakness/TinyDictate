import { getNativeModule, isNativeModuleAvailable, type Transcript } from '@native';
import { router, Stack, useLocalSearchParams } from 'expo-router';
import { useEffect, useState } from 'react';
import { ActivityIndicator, Alert, FlatList, Pressable, Share, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Icon, type IconName } from '@/components/Icon';
import { SegmentRow } from '@/components/TranscriptParts';
import { Button, IconButton, SwitchRow } from '@/components/ui';
import { languageLabel } from '@/data/languages';
import {
  fileTitle,
  formatLength,
  formatSegmentsAsSrt,
  formatSegmentsWithTimestamps,
  joinSegmentsAsText,
} from '@/data/subtitles';
import { useFileJobs } from '@/state/FileJobs';
import { makeStyles, useTheme } from '@/theme';

export default function TranscriptScreen() {
  const { id = '' } = useLocalSearchParams<{ id?: string }>();
  // A different transcript starts from scratch instead of briefly showing the last one.
  return <TranscriptView key={id} id={id} />;
}

function TranscriptView({ id }: { id: string }) {
  const { colors } = useTheme();
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const { deleteTranscript } = useFileJobs();
  const [transcript, setTranscript] = useState<Transcript | null | undefined>(undefined);
  const [showTimes, setShowTimes] = useState(false);
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    let active = true;
    const load = async () => {
      try {
        const found = isNativeModuleAvailable ? await getNativeModule().getTranscript(id) : null;
        if (active) setTranscript(found);
      } catch {
        if (active) setTranscript(null);
      }
    };
    load();
    return () => {
      active = false;
    };
  }, [id]);

  useEffect(() => {
    if (!copied) return;
    const timer = setTimeout(() => setCopied(false), 1600);
    return () => clearTimeout(timer);
  }, [copied]);

  const leave = () => {
    if (router.canGoBack()) router.back();
    else router.dismissTo('/files');
  };

  if (transcript === undefined) {
    return (
      <View style={styles.center}>
        <ActivityIndicator color={colors.accent} />
      </View>
    );
  }
  if (transcript === null) {
    return (
      <View style={styles.center}>
        <Text style={styles.missing}>This transcript is no longer on this phone.</Text>
        <Button label="See your files" variant="soft" onPress={() => router.dismissTo('/files')} />
      </View>
    );
  }

  const title = fileTitle(transcript.fileName);
  const text = () =>
    showTimes
      ? formatSegmentsWithTimestamps(transcript.segments)
      : joinSegmentsAsText(transcript.segments);
  const share = async (message: string, name: string) => {
    try {
      await Share.share({ title: name, message });
    } catch {
      Alert.alert('Could not share', 'The text may be too long to share.');
    }
  };
  const confirmDelete = () =>
    Alert.alert('Delete this transcript?', 'The audio file itself is not touched.', [
      { text: 'Keep', style: 'cancel' },
      {
        text: 'Delete',
        style: 'destructive',
        onPress: async () => {
          await deleteTranscript(id);
          leave();
        },
      },
    ]);

  return (
    <View style={styles.screen}>
      <Stack.Screen
        options={{
          title,
          headerRight: () => (
            <IconButton icon="trash-outline" label="Delete transcript" onPress={confirmDelete} />
          ),
        }}
      />
      <FlatList
        contentContainerStyle={styles.content}
        data={transcript.segments}
        initialNumToRender={20}
        keyExtractor={(_, index) => String(index)}
        ListHeaderComponent={
          <View>
            <Text style={styles.meta}>
              {[
                formatLength(transcript.durationSeconds),
                transcript.languages.map(languageLabel).join(', '),
                transcript.complete ? '' : 'Stopped before the end',
              ]
                .filter(Boolean)
                .join(' · ')}
            </Text>
            <View style={styles.times}>
              <SwitchRow title="Show times" value={showTimes} onChange={setShowTimes} />
            </View>
          </View>
        }
        renderItem={({ item }) => <SegmentRow segment={item} showTime={showTimes} />}
        style={styles.screen}
      />
      <View style={[styles.actions, { paddingBottom: insets.bottom + 12 }]}>
        <Action
          icon={copied ? 'checkmark' : 'copy-outline'}
          label={copied ? 'Copied' : 'Copy'}
          onPress={() => {
            try {
              getNativeModule().copyToClipboard(text());
              setCopied(true);
            } catch {
              Alert.alert('Could not copy', 'The text is too long for the clipboard.');
            }
          }}
        />
        <Action icon="share-social-outline" label="Share text" onPress={() => share(text(), title)} />
        <Action
          icon="chatbox-ellipses-outline"
          label="Subtitles"
          onPress={() => share(formatSegmentsAsSrt(transcript.segments), `${title}.srt`)}
        />
      </View>
    </View>
  );
}

function Action({ icon, label, onPress }: { icon: IconName; label: string; onPress: () => void }) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <View style={styles.actionClip}>
      <Pressable
        accessibilityRole="button"
        android_ripple={{ color: colors.ripple }}
        onPress={onPress}
        style={styles.action}
      >
        <Icon name={icon} size={20} color={colors.text} />
        <Text style={styles.actionText}>{label}</Text>
      </Pressable>
    </View>
  );
}

const useStyles = makeStyles((c) => ({
  screen: { flex: 1 },
  center: { flex: 1, justifyContent: 'center', gap: 20, padding: 24 },
  missing: { color: c.text, fontSize: 16, lineHeight: 23, textAlign: 'center' },
  content: { paddingHorizontal: 20, paddingTop: 4, paddingBottom: 20 },
  meta: { color: c.textMuted, fontSize: 14, lineHeight: 20 },
  times: { marginHorizontal: -16, marginBottom: 4 },
  actions: { flexDirection: 'row', gap: 8, paddingHorizontal: 16, paddingTop: 10 },
  actionClip: { flex: 1, borderRadius: 16, overflow: 'hidden', backgroundColor: c.sunken },
  action: { minHeight: 64, alignItems: 'center', justifyContent: 'center', gap: 4, paddingVertical: 8 },
  actionText: { color: c.text, fontSize: 13, fontWeight: '500' },
}));
