import Constants from 'expo-constants';
import { useState } from 'react';
import { Linking, ScrollView, Text } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Chevron, Row, Section } from '@/components/ui';
import { REPOSITORY, fetchLatestVersion, isNewerVersion } from '@/data/updates';
import { makeStyles } from '@/theme';

/** Google Play updates the app itself and does not allow links to downloads outside Play. */
const IS_PLAY_BUILD = process.env.EXPO_PUBLIC_STORE === 'play';

export default function AboutScreen() {
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  return (
    <ScrollView contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 24 }]}>
      <Text style={styles.promise}>
        What you say is turned into text on this phone. Audio is never uploaded or saved. The
        internet is only used to download languages and speech models{IS_PLAY_BUILD ? '' : ', and when you check for updates'}.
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
        {IS_PLAY_BUILD ? null : <UpdateRow />}
      </Section>
      <Text style={styles.version}>
        TinyDictate {Constants.expoConfig?.version}
        {'\n'}Speech recognition by TinyASR & Sherpa-ONNX
      </Text>
    </ScrollView>
  );
}

function UpdateRow() {
  const [state, setState] = useState<'idle' | 'checking' | 'latest' | 'failed' | { version: string }>('idle');
  const found = typeof state === 'object';

  const check = async () => {
    if (state === 'checking') return;
    // Android installs the download over this app and keeps everything in it.
    if (found || state === 'failed') return Linking.openURL(`${REPOSITORY}/releases/latest`);
    setState('checking');
    try {
      const version = await fetchLatestVersion();
      setState(isNewerVersion(version, Constants.expoConfig?.version ?? '0') ? { version } : 'latest');
    } catch {
      setState('failed');
    }
  };

  if (found) {
    return (
      <Row
        title={`Version ${state.version} is available`}
        detail="Opens the download page"
        trailing={<Chevron external />}
        onPress={check}
      />
    );
  }
  const detail = {
    idle: 'Asks GitHub for the newest version',
    checking: 'Checking…',
    latest: 'You have the newest version',
    failed: 'Could not check. Tap to open the download page',
  }[state];
  return (
    <Row
      title="Check for updates"
      detail={detail}
      trailing={state === 'failed' ? <Chevron external /> : undefined}
      onPress={check}
    />
  );
}

const useStyles = makeStyles((c) => ({
  content: { paddingHorizontal: 16, paddingTop: 4, gap: 24 },
  promise: { color: c.text, fontSize: 16, lineHeight: 24, paddingHorizontal: 16 },
  version: { color: c.textMuted, fontSize: 14, lineHeight: 21, textAlign: 'center' },
}));
