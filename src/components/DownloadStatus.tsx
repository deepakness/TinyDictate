import { Pressable, Text, View } from 'react-native';

import { ProgressBar } from '@/components/ui';
import { useAppState } from '@/state/AppState';
import { makeStyles } from '@/theme';

/** One quiet line for everything that is downloading. Renders nothing when there is nothing to say. */
export function DownloadStatus() {
  const styles = useStyles();
  const { downloads, downloadProgress, downloadError, resumeDownloads } = useAppState();
  const running = downloads.some((d) => d.status !== 'failed');

  if (running) {
    return (
      <View style={styles.wrap}>
        <Text style={styles.text}>
          Downloading speech models · {Math.round(downloadProgress * 100)}%
        </Text>
        <ProgressBar value={downloadProgress} />
      </View>
    );
  }
  if (downloads.length > 0) {
    return (
      <View style={[styles.wrap, styles.failed]}>
        <Text style={styles.failedText}>{downloadError ?? 'The download stopped.'}</Text>
        <Pressable accessibilityRole="button" hitSlop={12} onPress={resumeDownloads}>
          <Text style={styles.retry}>Try again</Text>
        </Pressable>
      </View>
    );
  }
  return null;
}

const useStyles = makeStyles((c) => ({
  wrap: { gap: 10, padding: 16, borderRadius: 18, backgroundColor: c.surface },
  text: { color: c.textMuted, fontSize: 14, fontVariant: ['tabular-nums'] },
  failed: { backgroundColor: c.dangerSoft },
  failedText: { color: c.danger, fontSize: 14, lineHeight: 20 },
  retry: { color: c.danger, fontSize: 15, fontWeight: '600' },
}));
