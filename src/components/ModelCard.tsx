import { Alert, Pressable, Text, View } from 'react-native';

import { ProgressBar } from '@/components/ui';
import {
  TINYASR_MODEL,
  modelSupportsLanguage,
  modelUsedForAuto,
  type AsrModelOption,
} from '@/data/extraModels';
import type { Language } from '@/data/languages';
import { formatBytes } from '@/data/modelCatalog';
import { engineLabel } from '@/data/quality';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

/** The model that comes with every language. */
export function FastModelCard({ inUse, detail }: { inUse: boolean; detail: string }) {
  const styles = useStyles();
  const { updateSettings } = useAppState();
  return (
    <View style={[styles.card, inUse && styles.cardInUse]}>
      <CardTitle title="Fast" tag={inUse ? 'In use' : undefined} />
      <Text style={styles.summary}>Words appear as you speak. Best for the keyboard.</Text>
      <Text style={styles.detail}>{detail}</Text>
      {!inUse ? (
        <Action
          label="Use this"
          onPress={() => updateSettings({ activeEngine: TINYASR_MODEL.id })}
        />
      ) : null}
    </View>
  );
}

/** A speech model with its download and use buttons. `language` is the one whose screen this is on. */
export function ModelCard({
  model,
  language,
  title,
  summary,
  filesFirst = false,
}: {
  model: AsrModelOption;
  language?: Language;
  title: string;
  summary: string;
  filesFirst?: boolean;
}) {
  const styles = useStyles();
  const {
    deviceRamGb,
    settings,
    languages,
    installedSherpaIds,
    partialSherpaModels,
    sherpaDownloads,
    updateSettings,
    downloadSherpaModel,
    cancelSherpaDownload,
    deleteSherpaModel,
  } = useAppState();

  const installed = installedSherpaIds.includes(model.id);
  const partial = partialSherpaModels.some((m) => m.fileName === model.id);
  const download = sherpaDownloads[model.id];
  const inUse = installed && settings.activeEngine === model.id;
  const forFiles = installed && settings.fileEngine === model.id && !inUse;
  const use = filesFirst ? 'files' : 'everywhere';
  const alsoFor = languages.filter(
    (l) => l.key !== language?.key && modelSupportsLanguage(model, l.code)
  );
  const name = engineLabel(model.id);
  const detail = [
    title === name ? formatBytes(model.totalBytes) : `${name}, ${formatBytes(model.totalBytes)}`,
    model.recommendedMinRamGb > deviceRamGb
      ? `For phones with ${model.recommendedMinRamGb} GB of memory. Yours has ${deviceRamGb} GB, so it may be slow or stop`
      : null,
  ]
    .filter(Boolean)
    .join('. ');

  const confirmDelete = () =>
    Alert.alert(
      `Delete ${name}?`,
      `This frees up to ${formatBytes(model.totalBytes)}. You can download it again anytime.`,
      [
        { text: 'Keep', style: 'cancel' },
        { text: 'Delete', style: 'destructive', onPress: () => deleteSherpaModel(model.id) },
      ]
    );

  const actions = () => {
    if (download?.status === 'active') {
      return (
        <View style={styles.progress}>
          <Text style={styles.detail}>
            Downloading, {Math.round(download.progress * 100)}% of {formatBytes(model.totalBytes)}
          </Text>
          <ProgressBar value={download.progress} />
          <Action label="Cancel" onPress={() => cancelSherpaDownload(model.id)} />
        </View>
      );
    }
    if (installed) {
      return (
        <View style={styles.actions}>
          {!inUse ? (
            <Action
              label="Use for everything"
              onPress={() => updateSettings({ activeEngine: model.id, fileEngine: 'auto' })}
            />
          ) : null}
          {!inUse ? (
            <Action
              label={forFiles ? 'Stop using for files' : 'Use for files only'}
              onPress={() => updateSettings({ fileEngine: forFiles ? 'auto' : model.id })}
            />
          ) : null}
          <Action label="Delete" danger onPress={confirmDelete} />
        </View>
      );
    }
    return (
      <>
        {download?.status === 'failed' ? (
          <Text style={styles.error}>{download.error ?? 'The download stopped.'}</Text>
        ) : null}
        <View style={styles.actions}>
          <Action
            label={
              download?.status === 'failed'
                ? 'Try again'
                : partial
                  ? 'Continue download'
                  : filesFirst
                    ? 'Download for files only'
                    : 'Download'
            }
            onPress={() => downloadSherpaModel(model.id, use)}
          />
          {partial ? <Action label="Delete" danger onPress={confirmDelete} /> : null}
        </View>
      </>
    );
  };

  return (
    <View style={[styles.card, inUse && styles.cardInUse]}>
      <CardTitle title={title} tag={inUse ? 'In use' : forFiles ? 'For files' : undefined} />
      <Text style={styles.summary}>{summary}</Text>
      <Text style={styles.detail}>{detail}</Text>
      {(inUse || !language) && alsoFor.length > 0 ? (
        <Text style={styles.detail}>
          {language ? 'Also used for' : 'Works with'} {alsoFor.map((l) => l.label).join(', ')}
        </Text>
      ) : null}
      {(inUse || forFiles) && !modelUsedForAuto(model, languages.map((l) => l.code)) ? (
        <Text style={styles.detail}>
          With Auto-detect, Fast is used instead, because this cannot tell all your languages apart.
        </Text>
      ) : null}
      {actions()}
    </View>
  );
}

function CardTitle({ title, tag }: { title: string; tag?: string }) {
  const styles = useStyles();
  return (
    <View style={styles.cardTitle}>
      <Text accessibilityRole="header" style={styles.title}>
        {title}
      </Text>
      {tag ? <Text style={styles.tag}>{tag}</Text> : null}
    </View>
  );
}

function Action({
  label,
  onPress,
  danger = false,
}: {
  label: string;
  onPress: () => void;
  danger?: boolean;
}) {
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
        <Text style={[styles.actionText, danger && { color: colors.danger }]}>{label}</Text>
      </Pressable>
    </View>
  );
}

const useStyles = makeStyles((c) => ({
  card: {
    gap: 6,
    padding: 16,
    borderRadius: 18,
    borderWidth: 2,
    borderColor: c.surface,
    backgroundColor: c.surface,
  },
  cardInUse: { borderColor: c.accent, backgroundColor: c.accentSoft },
  cardTitle: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  title: { flex: 1, color: c.text, fontSize: 18, fontWeight: '600' },
  tag: { color: c.accent, fontSize: 14, fontWeight: '500' },
  summary: { color: c.text, fontSize: 15, lineHeight: 21 },
  detail: { color: c.textMuted, fontSize: 14, lineHeight: 20 },
  error: { color: c.danger, fontSize: 14, lineHeight: 20 },
  progress: { gap: 10, paddingTop: 4 },
  actions: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  actionClip: {
    alignSelf: 'flex-start',
    marginTop: 6,
    borderRadius: 24,
    overflow: 'hidden',
    backgroundColor: c.sunken,
  },
  action: { minHeight: 48, justifyContent: 'center', paddingHorizontal: 20 },
  actionText: { color: c.text, fontSize: 15, fontWeight: '500' },
}));
