import { getNativeModule } from '@native';
import { useState } from 'react';
import { ScrollView, Text, TextInput, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Icon, type IconName } from '@/components/Icon';
import { Button, Chevron, Row, Section } from '@/components/ui';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

/** Setup of the floating button. Android and Google Play require the explanation before it is used. */
export default function FloatingButtonScreen() {
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const { settings, setup } = useAppState();
  const status = setup?.floatingButton ?? 'unavailable';

  return (
    <ScrollView
      contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 24 }]}
      keyboardShouldPersistTaps="handled"
    >
      {status === 'unavailable' ? (
        <Text style={styles.body}>The floating button needs Android 13 or newer.</Text>
      ) : !settings.floatingButtonAgreed ? (
        <Explanation isOn={status === 'on'} />
      ) : status === 'off' ? (
        <TurnOn />
      ) : (
        <Ready />
      )}
    </ScrollView>
  );
}

function Explanation({ isOn }: { isOn: boolean }) {
  const styles = useStyles();
  const { updateSettings } = useAppState();
  return (
    <>
      <Text style={styles.body}>
        A small button appears when you select a text field in any app. Tap it and speak, and keep
        using your own keyboard.
      </Text>
      <View style={styles.card}>
        <Text accessibilityRole="header" style={styles.heading}>
          What TinyDictate can access
        </Text>
        <Text style={styles.body}>
          The button uses Android’s accessibility service. TinyDictate uses it only to:
        </Text>
        <Point icon="text-outline" text="know when a text field is selected, and in which app" />
        <Point
          icon="eye-outline"
          text="read the text right before the cursor, for spacing, for guessing your language, and to undo"
        />
        <Point icon="create-outline" text="write the words you say into that field" />
        <Text style={styles.body}>
          It does not read the rest of your screen and does not appear in password fields. Your
          speech and text are not saved, and never leave this phone.
        </Text>
      </View>
      <Button
        label="Agree and continue"
        onPress={async () => {
          await updateSettings({ floatingButtonAgreed: true });
          if (!isOn) getNativeModule().openFloatingButtonSettings();
        }}
      />
      <Text style={styles.hint}>To say no, just go back. Everything else works without it.</Text>
    </>
  );
}

function TurnOn() {
  const styles = useStyles();
  const native = getNativeModule();
  return (
    <>
      <Text style={styles.body}>
        In Android’s accessibility settings, open TinyDictate floating button and switch it on. It
        may be under Downloaded apps.
      </Text>
      <Button
        label="Open accessibility settings"
        onPress={() => native.openFloatingButtonSettings()}
      />
      <Section title="Is the switch greyed out?">
        <Row
          title="Allow restricted settings"
          detail="Android blocks this for apps that were not installed from a store. Try the switch once, then open App info, tap the three dots at the top, and allow restricted settings"
          trailing={<Chevron external />}
          onPress={() => native.openAppSettings()}
        />
      </Section>
    </>
  );
}

function Ready() {
  const { colors } = useTheme();
  const styles = useStyles();
  const { refresh, updateSettings } = useAppState();
  const [text, setText] = useState('');

  const turnOff = async () => {
    await updateSettings({ floatingButtonAgreed: false });
    getNativeModule().turnOffFloatingButton();
    // Android needs a moment to turn the service off.
    setTimeout(refresh, 600);
  };

  return (
    <>
      <TextInput
        accessibilityLabel="Practice field"
        multiline
        onChangeText={setText}
        placeholder="Tap here to try it"
        placeholderTextColor={colors.textMuted}
        selectionColor={colors.accent}
        style={styles.input}
        value={text}
      />
      <View style={styles.card}>
        <Point icon="mic-outline" text="Tap to start, and tap again to stop" />
        <Point icon="move-outline" text="Drag it out of the way. It remembers the place" />
        <Point icon="close-outline" text="While it listens, hold it to cancel and remove the text" />
        <Point icon="eye-off-outline" text="Otherwise, hold it to hide it until the next text field" />
      </View>
      <Text style={styles.hint}>
        It stays away from password fields, and while the TinyDictate keyboard is open.
      </Text>
      <Button label="Turn off" variant="danger" onPress={turnOff} />
    </>
  );
}

function Point({ icon, text }: { icon: IconName; text: string }) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <View style={styles.point}>
      <Icon name={icon} size={20} color={colors.accent} />
      <Text style={styles.pointText}>{text}</Text>
    </View>
  );
}

const useStyles = makeStyles((c) => ({
  content: { paddingHorizontal: 16, paddingTop: 4, gap: 18 },
  card: { padding: 16, gap: 12, borderRadius: 18, backgroundColor: c.surface },
  heading: { color: c.text, fontSize: 17, fontWeight: '600' },
  body: { color: c.text, fontSize: 16, lineHeight: 23 },
  hint: { color: c.textMuted, fontSize: 14, lineHeight: 20, textAlign: 'center' },
  point: { flexDirection: 'row', gap: 12 },
  pointText: { flex: 1, color: c.text, fontSize: 16, lineHeight: 22 },
  input: {
    minHeight: 120,
    borderRadius: 18,
    padding: 16,
    textAlignVertical: 'top',
    color: c.text,
    backgroundColor: c.surface,
    fontSize: 17,
    lineHeight: 26,
  },
}));
