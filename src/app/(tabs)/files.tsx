import type { TranscriptInfo } from '@native';
import { router } from 'expo-router';
import { FlatList, Text, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { FileIcon } from '@/components/TranscriptParts';
import { Button, Chevron, ProgressBar, Row, TabHeader } from '@/components/ui';
import { languageLabel } from '@/data/languages';
import { fileTitle, formatEta, formatLength } from '@/data/subtitles';
import { useFileJobs, type FileJob } from '@/state/FileJobs';
import { makeStyles } from '@/theme';

export default function FilesScreen() {
  const styles = useStyles();
  const { job, transcripts, pickFile } = useFileJobs();
  // A finished file is in the list below; one that failed stays here until it is dealt with.
  const current = job && !(job.state === 'done' && job.saved) ? job : null;

  return (
    <SafeAreaView edges={['top']} style={styles.screen}>
      <TabHeader title="Audio files" />
      <FlatList
        contentContainerStyle={styles.content}
        data={transcripts}
        keyExtractor={(transcript) => transcript.id}
        ListHeaderComponent={
          <View style={styles.top}>
            <Button icon="add" label="Choose an audio file" onPress={pickFile} />
            <Text style={styles.hint}>Or share a voice note here from any app</Text>
            {current ? <CurrentFile job={current} /> : null}
            {transcripts.length > 0 ? (
              <Text accessibilityRole="header" style={styles.heading}>
                Finished
              </Text>
            ) : null}
          </View>
        }
        ListEmptyComponent={
          current ? undefined : (
            <Text style={styles.empty}>
              Turn recordings, voice notes and videos into text. It all happens on this phone, and
              every transcript is kept here.
            </Text>
          )
        }
        renderItem={({ item, index }) => (
          <View
            style={[
              styles.item,
              index === 0 && styles.first,
              index === transcripts.length - 1 && styles.last,
            ]}
          >
            <Row
              leading={<FileIcon />}
              title={fileTitle(item.fileName)}
              detail={describe(item)}
              trailing={<Chevron />}
              onPress={() => router.push({ pathname: '/transcript', params: { id: item.id } })}
            />
          </View>
        )}
      />
    </SafeAreaView>
  );
}

function CurrentFile({ job }: { job: FileJob }) {
  const styles = useStyles();
  const running = job.state === 'running';
  const status = running
    ? `${Math.round(job.progress * 100)}%, ${lowerFirst(formatEta(job.etaSeconds))}`
    : job.state === 'error'
      ? 'Could not finish'
      : 'No speech found';
  return (
    <View style={styles.current}>
      <Row
        leading={<FileIcon />}
        title={fileTitle(job.fileName)}
        detail={status}
        trailing={<Chevron />}
        onPress={() => router.push('/transcribing')}
      />
      {running ? <ProgressBar value={job.progress} style={styles.bar} /> : null}
    </View>
  );
}

function describe(transcript: TranscriptInfo): string {
  return [
    formatLength(transcript.durationSeconds),
    transcript.languages.map(languageLabel).join(', '),
    transcript.complete ? '' : 'Not finished',
  ]
    .filter(Boolean)
    .join(' · ');
}

const lowerFirst = (text: string) => text.charAt(0).toLowerCase() + text.slice(1);

const useStyles = makeStyles((c) => ({
  screen: { flex: 1, backgroundColor: c.background },
  content: { paddingHorizontal: 16, paddingTop: 8, paddingBottom: 20 },
  top: { gap: 14 },
  hint: { color: c.textMuted, fontSize: 14, textAlign: 'center' },
  heading: {
    color: c.textMuted,
    fontSize: 14,
    fontWeight: '500',
    marginLeft: 16,
    marginTop: 8,
    marginBottom: 8,
  },
  empty: {
    color: c.textMuted,
    fontSize: 16,
    lineHeight: 24,
    textAlign: 'center',
    paddingHorizontal: 20,
    paddingTop: 48,
  },
  current: { borderRadius: 18, overflow: 'hidden', backgroundColor: c.surface, paddingVertical: 4 },
  bar: { marginHorizontal: 16, marginTop: 2, marginBottom: 12 },
  item: { overflow: 'hidden', backgroundColor: c.surface },
  first: { borderTopLeftRadius: 18, borderTopRightRadius: 18, paddingTop: 4 },
  last: { borderBottomLeftRadius: 18, borderBottomRightRadius: 18, paddingBottom: 4 },
}));
