import { router } from 'expo-router';
import { ScrollView, Text, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { ModelUpdate } from '@/components/ModelUpdate';
import {
  Button,
  Chevron,
  IconButton,
  ProgressBar,
  Row,
  Section,
  SwitchRow,
  TabHeader,
} from '@/components/ui';
import { modelUsedForAuto } from '@/data/extraModels';
import type { Language } from '@/data/languages';
import { engineForLanguage, engineLabel, qualityOptions } from '@/data/quality';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

/** Everything about a language, including how well it is recognized, starts here. */
export default function LanguagesScreen() {
  const styles = useStyles();
  const { settings, languages, downloads, downloadError, resumeDownloads, updateSettings } =
    useAppState();
  const failed = downloads.length > 0 && downloads.every((d) => d.status === 'failed');

  return (
    <SafeAreaView edges={['top']} style={styles.screen}>
      <TabHeader title="Languages" />
      <ScrollView contentContainerStyle={styles.content}>
        {failed ? (
          <View style={styles.failed}>
            <Text style={styles.failedText}>{downloadError ?? 'The download stopped.'}</Text>
            <Button label="Try again" variant="soft" onPress={resumeDownloads} />
          </View>
        ) : null}
        <ModelUpdate />

        {languages.length > 0 ? (
          <Section>
            {languages.map((language) => (
              <LanguageRow key={language.key} language={language} />
            ))}
          </Section>
        ) : (
          <Text style={styles.empty}>Add the languages you speak to start dictating.</Text>
        )}

        <Button
          icon="add"
          label="Add a language"
          variant={languages.length > 0 ? 'soft' : 'primary'}
          onPress={() => router.push('/add-languages')}
        />

        <Section>
          <Row
            title="Speech models"
            detail="See all models and download more accurate ones"
            trailing={<Chevron />}
            onPress={() => router.push('/models')}
          />
        </Section>

        {languages.some((l) => l.code === 'hi') ? (
          <Section title="Hinglish">
            <SwitchRow
              title="Write Hindi in English letters"
              detail="“kal ki meeting” instead of “कल की meeting”"
              value={settings.hinglish}
              onChange={(hinglish) => updateSettings({ hinglish })}
            />
          </Section>
        ) : null}

        {languages.length > 1 ? (
          <Section title="When you speak more than one">
            <SwitchRow
              title="Switch while I talk"
              detail="Follows you between your languages, even inside a sentence"
              value={settings.autoSwitchLanguageMidDictation}
              onChange={(autoSwitchLanguageMidDictation) =>
                updateSettings({ autoSwitchLanguageMidDictation })
              }
            />
          </Section>
        ) : null}

        <Text style={styles.footer}>Everything here works offline once downloaded.</Text>
      </ScrollView>
    </SafeAreaView>
  );
}

function LanguageRow({ language }: { language: Language }) {
  const { colors } = useTheme();
  const styles = useStyles();
  const {
    settings,
    languages,
    installedFiles,
    installedSherpaIds,
    downloads,
    sherpaDownloads,
    removeLanguage,
  } = useAppState();

  if (!installedFiles.includes(language.packFile)) {
    const download = downloads.find((d) => d.file === language.packFile);
    const active = download?.status === 'active';
    const status = active
      ? `Downloading, ${Math.round(download.progress * 100)}%`
      : download?.status === 'queued'
        ? 'Waiting to download'
        : 'Not downloaded';
    return (
      <View style={styles.downloading}>
        <Row
          title={language.label}
          detail={status}
          trailing={
            <IconButton
              icon="close"
              label={download ? `Cancel ${language.label} download` : `Remove ${language.label}`}
              onPress={() => removeLanguage(language)}
            />
          }
        />
        {active ? <ProgressBar value={download.progress} style={styles.bar} /> : null}
      </View>
    );
  }

  const codes = languages.map((l) => l.code);
  const options = qualityOptions(language.code, codes);
  const engine = engineForLanguage(language.code, settings.activeEngine, installedSherpaIds);
  const pending = [options.more, options.most, ...options.others].find(
    (m) => m && sherpaDownloads[m.id]
  );
  const detail = () => {
    const label = `Speech model: ${engineLabel(engine.id)}`;
    if (pending) {
      const { status, progress } = sherpaDownloads[pending.id];
      const name = engineLabel(pending.id);
      return status === 'active'
        ? `${label}. Downloading ${name}, ${Math.round(progress * 100)}%`
        : `${label}. The ${name} download stopped`;
    }
    return modelUsedForAuto(engine, codes) ? label : `${label}. Fast with Auto-detect`;
  };
  return (
    <Row
      title={language.label}
      detail={detail()}
      trailing={
        <View style={styles.change}>
          <Text style={styles.changeText}>Change</Text>
          <Chevron />
        </View>
      }
      accessibilityLabel={`${language.label}, ${detail()}. Change`}
      detailColor={colors.textMuted}
      onPress={() => router.push({ pathname: '/quality', params: { key: language.key } })}
    />
  );
}

const useStyles = makeStyles((c) => ({
  screen: { flex: 1, backgroundColor: c.background },
  content: { flexGrow: 1, paddingHorizontal: 16, paddingTop: 8, paddingBottom: 20, gap: 18 },
  downloading: { paddingBottom: 6 },
  bar: { marginHorizontal: 16, marginBottom: 8 },
  change: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  changeText: { color: c.accent, fontSize: 15, fontWeight: '500' },
  failed: { gap: 14, padding: 16, borderRadius: 18, backgroundColor: c.dangerSoft },
  failedText: { color: c.danger, fontSize: 15, lineHeight: 21 },
  empty: { color: c.textMuted, fontSize: 16, lineHeight: 23, textAlign: 'center', padding: 24 },
  footer: { marginTop: 'auto', color: c.textMuted, fontSize: 14, textAlign: 'center' },
}));
