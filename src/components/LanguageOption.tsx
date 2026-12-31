import { Pressable, Text, View } from 'react-native';

import { Icon } from '@/components/Icon';
import type { Language } from '@/data/languages';
import { makeStyles, useTheme } from '@/theme';

/** Keeps Arabic, Urdu and other right-to-left names from reordering the size next to them. */
const isolate = (name: string) => `\u200e\u2068${name}\u2069`;

/** A language that can be ticked, with what it adds to the download. */
export function LanguageOption({
  language,
  size,
  selected,
  onPress,
}: {
  language: Language;
  size: string;
  selected: boolean;
  onPress: () => void;
}) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <Pressable
      accessibilityRole="checkbox"
      accessibilityState={{ checked: selected }}
      android_ripple={{ color: colors.ripple }}
      onPress={onPress}
      style={[styles.option, selected && styles.selected]}
    >
      <View style={styles.text}>
        <Text style={styles.name}>{language.label}</Text>
        <Text style={styles.detail}>
          {[language.nativeName && isolate(language.nativeName), size].filter(Boolean).join(' · ')}
        </Text>
      </View>
      <Icon
        name={selected ? 'checkmark-circle' : 'ellipse-outline'}
        size={26}
        color={selected ? colors.accent : colors.textMuted}
      />
    </Pressable>
  );
}

const useStyles = makeStyles((c) => ({
  option: {
    minHeight: 64,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    borderRadius: 16,
    overflow: 'hidden',
    paddingHorizontal: 16,
    paddingVertical: 8,
  },
  selected: { backgroundColor: c.accentSoft },
  text: { flex: 1, gap: 2 },
  name: { color: c.text, fontSize: 16, fontWeight: '500' },
  detail: { color: c.textMuted, fontSize: 14 },
}));
