import { addTinyAsrListener, type DictationAudioLevelEvent } from '@native';
import { useEffect, useState } from 'react';
import { ActivityIndicator, Animated, Pressable, Text, View } from 'react-native';

import { Icon } from '@/components/Icon';
import type { DictationStatus } from '@/state/useDictation';
import { makeStyles, useTheme } from '@/theme';

const BARS_PER_SIDE = 13;

const STATUS_LABEL: Record<DictationStatus, string> = {
  idle: 'Tap to speak',
  loading: 'Getting ready…',
  detecting: 'Detecting language…',
  listening: 'Listening',
  finalizing: 'Finishing up…',
};

/** The microphone with sound rippling outward from it, the same as on the voice keyboard. */
export function MicDock({
  status,
  language,
  onPress,
  onLanguage,
}: {
  status: DictationStatus;
  /** What it listens for, shown next to the status: "Auto, now Hindi". */
  language?: string;
  onPress: () => void;
  onLanguage?: () => void;
}) {
  const { colors } = useTheme();
  const styles = useStyles();
  const listening = status === 'listening' || status === 'detecting';
  const busy = status === 'loading' || status === 'finalizing';
  const [levels] = useState(() =>
    Array.from({ length: BARS_PER_SIDE }, () => new Animated.Value(REST))
  );

  useEffect(() => {
    if (!listening) return;
    const history: number[] = Array(BARS_PER_SIDE).fill(0);
    const subscription = addTinyAsrListener<DictationAudioLevelEvent>(
      'onDictationAudioLevel',
      ({ level }) => {
        history.unshift(Math.sqrt(Math.min(1, Math.max(0, level))));
        history.pop();
        Animated.parallel(
          levels.map((value, i) =>
            Animated.timing(value, {
              toValue: Math.max(REST, history[i] * (1 - (0.55 * i) / BARS_PER_SIDE)),
              duration: 110,
              useNativeDriver: true,
            })
          )
        ).start();
      }
    );
    return () => {
      subscription.remove();
      levels.forEach((value) =>
        Animated.timing(value, { toValue: REST, duration: 200, useNativeDriver: true }).start()
      );
    };
  }, [levels, listening]);

  const bars = (reverse: boolean) => (
    <View style={[styles.bars, reverse && styles.barsReverse]}>
      {levels.map((scaleY, i) => (
        <Animated.View
          key={i}
          style={[
            styles.bar,
            {
              backgroundColor: listening ? colors.accent : colors.textMuted,
              opacity: (listening ? 1 : 0.5) * (1 - i / BARS_PER_SIDE),
              transform: [{ scaleY }],
            },
          ]}
        />
      ))}
    </View>
  );

  return (
    <View style={styles.dock}>
      <View style={styles.stage}>
        {bars(true)}
        <View style={[styles.mic, listening && styles.micListening]}>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={listening ? 'Stop dictation' : 'Start dictation'}
            android_ripple={{ color: colors.ripple }}
            disabled={status === 'finalizing'}
            onPress={onPress}
            style={styles.micPress}
          >
            {busy ? (
              <ActivityIndicator color={colors.onAccent} />
            ) : (
              <Icon name={listening ? 'stop' : 'mic'} size={32} color={colors.onAccent} />
            )}
          </Pressable>
        </View>
        {bars(false)}
      </View>
      <Pressable
        accessibilityRole={onLanguage ? 'button' : undefined}
        accessibilityLabel={onLanguage ? `Dictation language: ${language}` : undefined}
        android_ripple={{ color: colors.ripple }}
        disabled={!onLanguage}
        onPress={onLanguage}
        style={styles.statusPress}
      >
        <Text accessibilityLiveRegion="polite" numberOfLines={1} style={styles.status}>
          {[STATUS_LABEL[status], language].filter(Boolean).join(' · ')}
        </Text>
        {onLanguage ? <Icon name="chevron-down" size={16} color={colors.textMuted} /> : null}
      </Pressable>
    </View>
  );
}

const BAR_HEIGHT = 60;
const REST = 3 / BAR_HEIGHT;

const useStyles = makeStyles((c) => ({
  dock: { alignItems: 'center', gap: 8 },
  stage: { flexDirection: 'row', alignItems: 'center', gap: 18, height: 84 },
  bars: { flex: 1, flexDirection: 'row', alignItems: 'center', gap: 4 },
  barsReverse: { flexDirection: 'row-reverse' },
  bar: { width: 3, height: BAR_HEIGHT, borderRadius: 1.5 },
  mic: { width: 84, height: 84, borderRadius: 42, overflow: 'hidden', backgroundColor: c.accent },
  micListening: { borderRadius: 30 },
  micPress: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  statusPress: {
    minHeight: 48,
    maxWidth: '100%',
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    paddingHorizontal: 18,
    borderRadius: 24,
    overflow: 'hidden',
  },
  status: { flexShrink: 1, color: c.textMuted, fontSize: 15 },
}));
