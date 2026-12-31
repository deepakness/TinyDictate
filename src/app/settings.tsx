import { getNativeModule } from '@native';
import type { ThemeMode } from '@native';
import Constants from 'expo-constants';
import { router } from 'expo-router';
import { useEffect, useRef, useState } from 'react';
import { Linking, ScrollView, Text, TextInput, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Chevron, Row, Section, Segmented, SwitchRow } from '@/components/ui';
import { findAsrModel } from '@/data/extraModels';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

const REPOSITORY = 'https://github.com/deepakness/TinyDictate';

/** Google Play updates the app itself and does not allow links to downloads outside Play. */
const IS_PLAY_BUILD = process.env.EXPO_PUBLIC_STORE === 'play';

const THEMES: { label: string; value: ThemeMode }[] = [
  { label: 'System', value: 'system' },
  { label: 'Light', value: 'light' },
  { label: 'Dark', value: 'dark' },
];

const KEEP_READY = [
  { label: '30 sec', value: 30 },
  { label: '1 min', value: 60 },
  { label: '2 min', value: 120 },
  { label: '5 min', value: 300 },
];

export default function SettingsScreen() {
  const { colors } = useTheme();
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const { settings, setup, languages, updateSettings } = useAppState();
  const [customWordsDraft, setCustomWordsDraft] = useState(settings.customWords);
  const savedCustomWordsRef = useRef(settings.customWords);
  const draftCustomWordsRef = useRef(customWordsDraft);
  const updateSettingsRef = useRef(updateSettings);
  const activeModel = findAsrModel(settings.activeEngine);

  useEffect(() => {
    savedCustomWordsRef.current = settings.customWords;
  }, [settings.customWords]);

  useEffect(() => {
    draftCustomWordsRef.current = customWordsDraft;
    updateSettingsRef.current = updateSettings;
  }, [customWordsDraft, updateSettings]);

  // Debounced auto-save while typing so back gestures never lose unsaved custom words
  useEffect(() => {
    if (customWordsDraft === savedCustomWordsRef.current) return;
    const timer = setTimeout(() => {
      savedCustomWordsRef.current = customWordsDraft;
      updateSettingsRef.current({ customWords: customWordsDraft });
    }, 400);
    return () => clearTimeout(timer);
  }, [customWordsDraft]);

  // Flush any pending edit immediately on unmount (e.g. fast back swipe)
  useEffect(() => {
    return () => {
      if (draftCustomWordsRef.current !== savedCustomWordsRef.current) {
        updateSettingsRef.current({ customWords: draftCustomWordsRef.current });
      }
    };
  }, []);

  return (
    <ScrollView contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 24 }]}>
      <Section>
        <Row
          title="Languages"
          detail={languages.map((l) => l.label).join(', ') || 'None yet'}
          trailing={<Chevron />}
          onPress={() => router.push('/languages')}
        />
        <Row
          title="Speech models"
          detail={activeModel?.name ?? 'TinyASR (Default)'}
          trailing={<Chevron />}
          onPress={() => router.push('/models')}
        />
        <Row
          title="Transcribe audio file"
          detail="Upload or share voice notes and recordings (offline, no size limit)"
          trailing={<Chevron />}
          onPress={() => router.push('/transcribe')}
        />
      </Section>

      <Section title="Voice keyboard">
        <Row
          title="TinyDictate keyboard"
          detail={setup?.imeEnabled ? 'On' : 'Off. Turn it on in Android settings'}
          detailColor={setup?.imeEnabled ? colors.success : colors.danger}
          trailing={<Chevron external />}
          onPress={() => getNativeModule().openInputMethodSettings()}
        />
        <SwitchRow
          title="Listen right away"
          detail="Start as soon as the keyboard opens"
          value={settings.autoStartListening}
          onChange={(autoStartListening) => updateSettings({ autoStartListening })}
        />
        <SwitchRow
          title="Switch back when done"
          detail="Return to your usual keyboard after dictating"
          value={settings.autoSwitchBack}
          onChange={(autoSwitchBack) => updateSettings({ autoSwitchBack })}
        />
        <SwitchRow
          title="Vibrate on tap"
          value={settings.hapticFeedback}
          onChange={(hapticFeedback) => updateSettings({ hapticFeedback })}
        />
      </Section>

      <Section title="Dictation">
        <SwitchRow
          title="Stop when I pause"
          detail="Finish by itself when you stop talking"
          value={settings.autoStopOnSilence}
          onChange={(autoStopOnSilence) => updateSettings({ autoStopOnSilence })}
        />
        <SwitchRow
          title="Switch languages while I speak"
          detail="With Auto-detect, follow you from one language to another, even mid-sentence"
          value={settings.autoSwitchLanguageMidDictation}
          onChange={(autoSwitchLanguageMidDictation) =>
            updateSettings({ autoSwitchLanguageMidDictation })
          }
        />
        <SwitchRow
          title="Higher accuracy"
          detail="Turn off if your phone feels slow"
          value={settings.beamWidth > 1}
          onChange={(accurate) => updateSettings({ beamWidth: accurate ? 4 : 1 })}
        />
        <SwitchRow
          title="Split long text into paragraphs"
          value={settings.enableParagraphs}
          onChange={(enableParagraphs) => updateSettings({ enableParagraphs })}
        />
        <View style={styles.customWordsBox}>
          <Text style={styles.customWordsTitle}>Custom words</Text>
          <Text style={styles.customWordsHint}>
            Names, acronyms or jargon (comma separated) to help recognition
          </Text>
          <TextInput
            accessibilityLabel="Custom words"
            multiline
            onBlur={() => {
              if (customWordsDraft !== savedCustomWordsRef.current) {
                savedCustomWordsRef.current = customWordsDraft;
                updateSettings({ customWords: customWordsDraft });
              }
            }}
            onChangeText={setCustomWordsDraft}
            placeholder="e.g. TinyDictate, Kubernetes, Deepak"
            placeholderTextColor={colors.textMuted}
            selectionColor={colors.accent}
            style={styles.customWordsInput}
            value={customWordsDraft}
          />
        </View>
        <Segmented
          label="Stay ready after dictating"
          options={KEEP_READY}
          value={settings.idleUnloadSeconds}
          onChange={(idleUnloadSeconds) => updateSettings({ idleUnloadSeconds })}
        />
        <Text style={styles.note}>Longer starts faster next time, but uses more memory.</Text>
      </Section>

      <Section title="Appearance">
        <Segmented
          label="Theme"
          options={THEMES}
          value={settings.themeMode}
          onChange={(themeMode) => updateSettings({ themeMode })}
        />
      </Section>

      <Section title="More">
        <Row
          title="Use in other keyboards"
          detail="Make TinyDictate the voice input for HeliBoard, FlorisBoard and others"
          trailing={<Chevron external />}
          onPress={() => getNativeModule().openVoiceInputSettings()}
        />
        <Row title="Set up again" trailing={<Chevron />} onPress={() => router.push('/onboarding')} />
        {IS_PLAY_BUILD ? null : (
          <Row
            title="Check for updates"
            detail={`Opens the download page. You have version ${Constants.expoConfig?.version}`}
            trailing={<Chevron external />}
            onPress={() => Linking.openURL(`${REPOSITORY}/releases/latest`)}
          />
        )}
        <Row
          title="Privacy policy"
          detail="What you say stays on this phone"
          trailing={<Chevron external />}
          onPress={() => Linking.openURL(`${REPOSITORY}/blob/main/PRIVACY.md`)}
        />
        <Row
          title="Source code"
          detail="TinyDictate is free and open source"
          trailing={<Chevron external />}
          onPress={() => Linking.openURL(REPOSITORY)}
        />
      </Section>

      <Text style={styles.version}>
        TinyDictate {Constants.expoConfig?.version}
        {'\n'}Speech recognition by TinyASR & Sherpa-ONNX
      </Text>
    </ScrollView>
  );
}

const useStyles = makeStyles((c) => ({
  content: { paddingHorizontal: 16, paddingTop: 4, gap: 24 },
  customWordsBox: { paddingHorizontal: 16, paddingVertical: 10, gap: 6 },
  customWordsTitle: { color: c.text, fontSize: 16 },
  customWordsHint: { color: c.textMuted, fontSize: 13, lineHeight: 18 },
  customWordsInput: {
    minHeight: 44,
    borderRadius: 12,
    backgroundColor: c.sunken,
    color: c.text,
    paddingHorizontal: 12,
    paddingVertical: 10,
    fontSize: 15,
  },
  note: {
    color: c.textMuted,
    fontSize: 14,
    lineHeight: 19,
    paddingHorizontal: 16,
    paddingBottom: 12,
  },
  version: { color: c.textMuted, fontSize: 14, lineHeight: 21, textAlign: 'center' },
}));
