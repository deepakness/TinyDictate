import { router, Stack, useLocalSearchParams } from 'expo-router';
import { useState } from 'react';
import { Alert, Pressable, ScrollView, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Icon } from '@/components/Icon';
import { Button, ProgressBar } from '@/components/ui';
import {
  TINYASR_MODEL,
  modelSupportsLanguage,
  modelUsedForAuto,
  type AsrModelOption,
} from '@/data/extraModels';
import { findLanguage, type Language } from '@/data/languages';
import { formatBytes } from '@/data/modelCatalog';
import { engineForLanguage, engineLabel, qualityOptions } from '@/data/quality';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

/** How well one language is recognized. Extra models are offered by what they do for it. */
export default function QualityScreen() {
  const { key } = useLocalSearchParams<{ key?: string }>();
  const language = findLanguage(key ?? '');
  if (!language) return <Stack.Screen options={{ title: 'Language' }} />;
  return (
    <>
      <Stack.Screen options={{ title: language.label }} />
      <Quality language={language} />
    </>
  );
}

function Quality({ language }: { language: Language }) {
  const { colors } = useTheme();
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const {
    settings,
    languages,
    installedSherpaIds,
    partialSherpaModels,
    sherpaDownloads,
    updateSettings,
    removeLanguage,
  } = useAppState();

  const codes = languages.map((l) => l.code);
  const { more, most, others } = qualityOptions(language.code, codes);
  const engine = engineForLanguage(language.code, settings.activeEngine, installedSherpaIds);
  const isTouched = (model: AsrModelOption) =>
    installedSherpaIds.includes(model.id) ||
    Boolean(sherpaDownloads[model.id]) ||
    partialSherpaModels.some((m) => m.fileName === model.id);
  // Anything already on the phone is always in view, so it can be used or deleted.
  const [showAll, setShowAll] = useState(false);
  const listed = showAll ? others : others.filter(isTouched);

  const confirmRemove = () => {
    const shared = languages.some(
      (l) => l.key !== language.key && l.packFile === language.packFile
    );
    Alert.alert(
      `Remove ${language.label}?`,
      shared
        ? 'TinyDictate will stop listening for it.'
        : 'What was downloaded only for it is deleted from this phone. You can download it again anytime.',
      [
        { text: 'Keep', style: 'cancel' },
        {
          text: 'Remove',
          style: 'destructive',
          onPress: () => {
            removeLanguage(language);
            if (router.canGoBack()) router.back();
            else router.replace('/languages');
          },
        },
      ]
    );
  };

  return (
    <ScrollView contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 20 }]}>
      <View style={[styles.card, engine === TINYASR_MODEL && styles.cardInUse]}>
        <CardTitle title="Fast" tag={engine === TINYASR_MODEL ? 'In use' : undefined} />
        <Text style={styles.summary}>Words appear as you speak. Best for the keyboard.</Text>
        <Text style={styles.detail}>TinyASR, {formatBytes(language.packBytes)}</Text>
        {engine !== TINYASR_MODEL ? (
          <Action
            label="Use this"
            onPress={() => updateSettings({ activeEngine: TINYASR_MODEL.id })}
          />
        ) : null}
      </View>

      {more ? (
        <ModelCard
          model={more}
          language={language}
          title="More accurate"
          summary="Text appears after each pause. Good with accents."
        />
      ) : null}
      {most ? (
        <ModelCard
          model={most}
          language={language}
          title="Most accurate"
          summary="Slower. Best kept for audio files."
          filesFirst
        />
      ) : null}
      {listed.map((model) => (
        <ModelCard
          key={model.id}
          model={model}
          language={language}
          title={engineLabel(model.id)}
          summary={model.summary}
          filesFirst={model.bestFor === 'files'}
        />
      ))}
      {!showAll && listed.length < others.length ? (
        <Pressable
          accessibilityRole="button"
          android_ripple={{ color: colors.ripple }}
          onPress={() => setShowAll(true)}
          style={styles.showAll}
        >
          <Text style={styles.showAllText}>Show other speech models</Text>
          <Icon name="chevron-down" size={18} color={colors.textMuted} />
        </Pressable>
      ) : null}

      <View style={styles.remove}>
        <Button label={`Remove ${language.label}`} variant="danger" onPress={confirmRemove} />
      </View>
    </ScrollView>
  );
}

function ModelCard({
  model,
  language,
  title,
  summary,
  filesFirst = false,
}: {
  model: AsrModelOption;
  language: Language;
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
    (l) => l.key !== language.key && modelSupportsLanguage(model, l.code)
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
      {inUse && alsoFor.length > 0 ? (
        <Text style={styles.detail}>
          Also used for {alsoFor.map((l) => l.label).join(', ')}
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
  content: { flexGrow: 1, paddingHorizontal: 16, paddingTop: 8, gap: 14 },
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
  showAll: {
    minHeight: 48,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 6,
  },
  showAllText: { color: c.textMuted, fontSize: 15, fontWeight: '500' },
  remove: { marginTop: 'auto', paddingTop: 8 },
}));
