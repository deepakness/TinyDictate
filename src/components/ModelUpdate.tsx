import { Text, View } from 'react-native';

import { Button, IconButton, ProgressBar } from '@/components/ui';
import { totalBytes } from '@/data/languages';
import { formatBytes } from '@/data/modelCatalog';
import { useAppState } from '@/state/AppState';
import { makeStyles } from '@/theme';

/** Offers better versions of models the user has. Renders nothing when everything is current. */
export function ModelUpdate() {
  const styles = useStyles();
  const { modelUpdates, downloads, updateModels, cancelModelUpdates } = useAppState();
  if (modelUpdates.length === 0) return null;

  const mine = downloads.filter((d) => modelUpdates.some((u) => u.file === d.file));
  // A failed download has its own message with a way to try again.
  if (mine.some((d) => d.status === 'failed')) return null;

  const english = modelUpdates.every((u) => u.file === 'en.tzf');
  const size = formatBytes(totalBytes(modelUpdates));
  if (mine.length > 0) {
    const bytes = totalBytes(mine);
    const progress = mine.reduce((sum, d) => sum + d.progress * d.bytes, 0) / bytes;
    return (
      <View style={styles.card}>
        <View style={styles.header}>
          <Text style={styles.title}>
            {english ? 'Getting better English' : 'Updating speech models'}, {Math.round(progress * 100)}%
          </Text>
          <IconButton icon="close" label="Cancel the update" onPress={cancelModelUpdates} />
        </View>
        <ProgressBar value={progress} />
      </View>
    );
  }
  return (
    <View style={styles.card}>
      <Text style={styles.title}>
        {english ? 'Better English is available' : 'Better speech models are available'}
      </Text>
      <Text style={styles.detail}>
        {english ? 'It makes fewer mistakes. ' : ''}You can keep dictating while it downloads.
      </Text>
      <Button label={`Download ${size}`} variant="soft" onPress={updateModels} />
    </View>
  );
}

const useStyles = makeStyles((c) => ({
  card: { gap: 10, padding: 16, borderRadius: 18, backgroundColor: c.surface },
  header: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  title: { flexShrink: 1, color: c.text, fontSize: 16, fontWeight: '500', fontVariant: ['tabular-nums'] },
  detail: { color: c.textMuted, fontSize: 14, lineHeight: 20 },
}));
