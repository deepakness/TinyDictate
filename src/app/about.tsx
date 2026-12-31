import Constants from 'expo-constants';
import { Linking, ScrollView, Text } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Chevron, Row, Section } from '@/components/ui';
import { makeStyles } from '@/theme';

const REPOSITORY = 'https://github.com/deepakness/TinyDictate';

/** Google Play updates the app itself and does not allow links to downloads outside Play. */
const IS_PLAY_BUILD = process.env.EXPO_PUBLIC_STORE === 'play';

export default function AboutScreen() {
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  return (
    <ScrollView contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 24 }]}>
      <Text style={styles.promise}>
        What you say is turned into text on this phone. Audio is never uploaded or saved. The
        internet is only used to download languages and speech models.
      </Text>
      <Section>
        <Row
          title="Privacy policy"
          trailing={<Chevron external />}
          onPress={() => Linking.openURL(`${REPOSITORY}/blob/main/PRIVACY.md`)}
        />
        <Row
          title="Source code"
          detail="TinyDictate is free and open source"
          trailing={<Chevron external />}
          onPress={() => Linking.openURL(REPOSITORY)}
        />
        {IS_PLAY_BUILD ? null : (
          <Row
            title="Check for updates"
            detail="Opens the download page"
            trailing={<Chevron external />}
            onPress={() => Linking.openURL(`${REPOSITORY}/releases/latest`)}
          />
        )}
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
  promise: { color: c.text, fontSize: 16, lineHeight: 24, paddingHorizontal: 16 },
  version: { color: c.textMuted, fontSize: 14, lineHeight: 21, textAlign: 'center' },
}));
