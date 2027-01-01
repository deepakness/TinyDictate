import { getNativeModule } from '@native';
import { router } from 'expo-router';
import { ScrollView, Text } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Chevron, Row, Section, Segmented, SwitchRow } from '@/components/ui';
import { useAppState } from '@/state/AppState';
import { makeStyles } from '@/theme';

const KEEP_READY = [
  { label: '30 sec', value: 30 },
  { label: '1 min', value: 60 },
  { label: '2 min', value: 120 },
  { label: '5 min', value: 300 },
];

export default function AdvancedScreen() {
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const { settings, updateSettings } = useAppState();

  return (
    <ScrollView contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 24 }]}>
      <Section title="Speed and memory">
        <SwitchRow
          title="Take more care with each word"
          detail="For the Fast model. Turn off if your phone feels slow"
          value={settings.beamWidth > 1}
          onChange={(accurate) => updateSettings({ beamWidth: accurate ? 4 : 1 })}
        />
        <Segmented
          label="Stay ready after dictating"
          options={KEEP_READY}
          value={settings.idleUnloadSeconds}
          onChange={(idleUnloadSeconds) => updateSettings({ idleUnloadSeconds })}
        />
        <Text style={styles.note}>Longer starts faster next time, but uses more memory.</Text>
      </Section>

      <Section title="Setup">
        <Row
          title="Use in other keyboards"
          detail="Make TinyDictate the voice input for HeliBoard, FlorisBoard and others"
          trailing={<Chevron external />}
          onPress={() => getNativeModule().openVoiceInputSettings()}
        />
        <Row title="Set up again" trailing={<Chevron />} onPress={() => router.push('/onboarding')} />
      </Section>
    </ScrollView>
  );
}

const useStyles = makeStyles((c) => ({
  content: { paddingHorizontal: 16, paddingTop: 4, gap: 24 },
  note: {
    color: c.textMuted,
    fontSize: 14,
    lineHeight: 19,
    paddingHorizontal: 16,
    paddingBottom: 12,
  },
}));
