import { getNativeModule, type ThemeMode } from '@native';
import { router } from 'expo-router';
import { ScrollView } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Chevron, Row, Section, Segmented, SwitchRow } from '@/components/ui';
import { chosenModel, engineLabel } from '@/data/quality';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

const THEMES: { label: string; value: ThemeMode }[] = [
  { label: 'System', value: 'system' },
  { label: 'Light', value: 'light' },
  { label: 'Dark', value: 'dark' },
];

/** Only what is not elsewhere: languages, quality and audio files have their own tabs. */
export default function SettingsScreen() {
  const { colors } = useTheme();
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const { settings, setup, installedSherpaIds, updateSettings } = useAppState();
  const model = chosenModel(settings.activeEngine, installedSherpaIds);

  return (
    <ScrollView contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 24 }]}>
      <Section>
        <Row
          title="Speech models"
          detail={`${engineLabel(model.id)} is in use. See all models and download others`}
          trailing={<Chevron />}
          onPress={() => router.push('/models')}
        />
      </Section>

      {setup && setup.floatingButton !== 'unavailable' ? (
        <Section>
          <Row
            title="Floating button"
            detail={
              setup.floatingButton === 'on' && settings.floatingButtonAgreed
                ? 'On. Appears when you select a text field'
                : 'Dictate in any app and keep your own keyboard'
            }
            trailing={<Chevron />}
            onPress={() => router.push('/floating-button')}
          />
        </Section>
      ) : null}

      <Section title="Voice keyboard">
        {setup && !setup.imeEnabled ? (
          <Row
            title="TinyDictate keyboard"
            detail="Off. Turn it on in Android settings"
            detailColor={colors.danger}
            trailing={<Chevron external />}
            onPress={() => getNativeModule().openInputMethodSettings()}
          />
        ) : null}
        <SwitchRow
          title="Listen right away"
          detail="Start when the keyboard opens"
          value={settings.autoStartListening}
          onChange={(autoStartListening) => updateSettings({ autoStartListening })}
        />
        <SwitchRow
          title="Stop when I pause"
          detail="After about 10 seconds of silence"
          value={settings.autoStopOnSilence}
          onChange={(autoStopOnSilence) => updateSettings({ autoStopOnSilence })}
        />
        <SwitchRow
          title="Switch back when done"
          detail="Return to your usual keyboard"
          value={settings.autoSwitchBack}
          onChange={(autoSwitchBack) => updateSettings({ autoSwitchBack })}
        />
        <SwitchRow
          title="Vibrate on tap"
          value={settings.hapticFeedback}
          onChange={(hapticFeedback) => updateSettings({ hapticFeedback })}
        />
      </Section>

      <Section title="Text">
        <Row
          title="My words"
          detail={settings.customWords.trim() || 'Names and terms it should know'}
          trailing={<Chevron />}
          onPress={() => router.push('/my-words')}
        />
        <SwitchRow
          title="Split into paragraphs"
          value={settings.enableParagraphs}
          onChange={(enableParagraphs) => updateSettings({ enableParagraphs })}
        />
      </Section>

      <Section title="App">
        <Segmented
          label="Theme"
          options={THEMES}
          value={settings.themeMode}
          onChange={(themeMode) => updateSettings({ themeMode })}
        />
        <Row
          title="Advanced"
          detail="Speed, memory, other keyboards"
          trailing={<Chevron />}
          onPress={() => router.push('/advanced')}
        />
        <Row
          title="About and privacy"
          detail="Speech stays on this phone"
          trailing={<Chevron />}
          onPress={() => router.push('/about')}
        />
      </Section>
    </ScrollView>
  );
}

const useStyles = makeStyles(() => ({
  content: { paddingHorizontal: 16, paddingTop: 4, gap: 24 },
}));
