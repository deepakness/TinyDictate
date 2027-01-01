import { router, Stack, useLocalSearchParams } from 'expo-router';
import { useState } from 'react';
import { Alert, Pressable, ScrollView, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Icon } from '@/components/Icon';
import { FastModelCard, ModelCard } from '@/components/ModelCard';
import { Button } from '@/components/ui';
import { TINYASR_MODEL, type AsrModelOption } from '@/data/extraModels';
import { findLanguage, type Language } from '@/data/languages';
import { formatBytes } from '@/data/modelCatalog';
import { engineForLanguage, engineLabel, isFilesFirst, qualityOptions } from '@/data/quality';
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
  const hidden = others.length - listed.length;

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
      <FastModelCard
        inUse={engine === TINYASR_MODEL}
        detail={`TinyASR, ${formatBytes(language.packBytes)}`}
      />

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
          filesFirst={isFilesFirst(model)}
        />
      ))}
      {hidden > 0 ? (
        <Pressable
          accessibilityRole="button"
          android_ripple={{ color: colors.ripple }}
          onPress={() => setShowAll(true)}
          style={styles.showAll}
        >
          <Text style={styles.showAllText}>
            Show {hidden} more speech {hidden === 1 ? 'model' : 'models'}
          </Text>
          <Icon name="chevron-down" size={18} color={colors.textMuted} />
        </Pressable>
      ) : null}

      <View style={styles.remove}>
        <Button label={`Remove ${language.label}`} variant="danger" onPress={confirmRemove} />
      </View>
    </ScrollView>
  );
}

const useStyles = makeStyles((c) => ({
  content: { flexGrow: 1, paddingHorizontal: 16, paddingTop: 8, gap: 14 },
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
