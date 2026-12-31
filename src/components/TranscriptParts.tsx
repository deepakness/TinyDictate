import type { FileTranscriptSegment } from '@native';
import { memo } from 'react';
import { Text, View } from 'react-native';

import { Icon } from '@/components/Icon';
import { formatDuration } from '@/data/subtitles';
import { makeStyles, useTheme } from '@/theme';

/** One stretch of speech, with when it was said if `showTime` is set. */
export const SegmentRow = memo(function SegmentRow({
  segment,
  showTime,
}: {
  segment: FileTranscriptSegment;
  showTime: boolean;
}) {
  const styles = useStyles();
  return (
    <View style={styles.segment}>
      {showTime ? <Text style={styles.time}>{formatDuration(segment.start)}</Text> : null}
      <Text selectable style={styles.text}>
        {segment.text.trim()}
      </Text>
    </View>
  );
});

export function FileIcon() {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <View style={styles.icon}>
      <Icon name="musical-notes-outline" size={22} color={colors.accent} />
    </View>
  );
}

const useStyles = makeStyles((c) => ({
  segment: { flexDirection: 'row', gap: 12, paddingVertical: 8 },
  time: {
    minWidth: 44,
    color: c.textMuted,
    fontSize: 14,
    lineHeight: 26,
    fontVariant: ['tabular-nums'],
  },
  text: { flex: 1, color: c.text, fontSize: 17, lineHeight: 26 },
  icon: {
    width: 44,
    height: 44,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: c.accentSoft,
  },
}));
