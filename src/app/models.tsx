import { router } from 'expo-router';
import { ScrollView, Text } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { FastModelCard, ModelCard } from '@/components/ModelCard';
import { Chevron, Row, Section } from '@/components/ui';
import { TINYASR_MODEL } from '@/data/extraModels';
import { formatBytes } from '@/data/modelCatalog';
import { chosenModel, engineLabel, isFilesFirst, modelsForLanguages } from '@/data/quality';
import { useAppState } from '@/state/AppState';
import { makeStyles } from '@/theme';

/** Every speech model in one place. The same choices are also under each language. */
export default function ModelsScreen() {
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const { settings, languages, installedSherpaIds, partialSherpaModels, sherpaDownloads } =
    useAppState();

  const { usable, other } = modelsForLanguages(
    languages.map((l) => l.code),
    [
      ...installedSherpaIds,
      ...partialSherpaModels.map((m) => m.fileName),
      ...Object.keys(sherpaDownloads),
    ]
  );

  return (
    <ScrollView contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 24 }]}>
      <Text style={styles.intro}>
        Fast comes with every language. You can also download a larger model for more accurate text.
        All of them work offline.
      </Text>
      <FastModelCard
        inUse={chosenModel(settings.activeEngine, installedSherpaIds) === TINYASR_MODEL}
        detail={`TinyASR, about ${formatBytes(TINYASR_MODEL.totalBytes)} for each language`}
      />
      {usable.map((model) => (
        <ModelCard
          key={model.id}
          model={model}
          title={engineLabel(model.id)}
          summary={model.summary}
          filesFirst={isFilesFirst(model)}
        />
      ))}
      {other.length > 0 ? (
        <Section title="For languages you have not added">
          {other.map((model) => (
            <Row
              key={model.id}
              title={engineLabel(model.id)}
              detail={`${model.languageSummary}, ${formatBytes(model.totalBytes)}`}
              trailing={<Chevron />}
              onPress={() => router.push('/add-languages')}
            />
          ))}
        </Section>
      ) : null}
    </ScrollView>
  );
}

const useStyles = makeStyles((c) => ({
  content: { paddingHorizontal: 16, paddingTop: 4, gap: 14 },
  intro: { color: c.textMuted, fontSize: 15, lineHeight: 21, paddingHorizontal: 4, paddingBottom: 4 },
}));
