import { useEffect, useRef, useState } from 'react';
import { ScrollView, Text, TextInput } from 'react-native';

import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

/** Saves by itself while typing, and once more when leaving so a quick back loses nothing. */
export default function MyWordsScreen() {
  const { colors } = useTheme();
  const styles = useStyles();
  const { settings, updateSettings } = useAppState();
  const [draft, setDraft] = useState(settings.customWords);
  const saved = useRef(settings.customWords);
  const latest = useRef({ draft, updateSettings });

  useEffect(() => {
    latest.current = { draft, updateSettings };
  }, [draft, updateSettings]);

  useEffect(() => {
    if (draft === saved.current) return;
    const timer = setTimeout(() => {
      saved.current = draft;
      latest.current.updateSettings({ customWords: draft });
    }, 400);
    return () => clearTimeout(timer);
  }, [draft]);

  useEffect(
    () => () => {
      const { draft: last, updateSettings: save } = latest.current;
      if (last !== saved.current) save({ customWords: last });
    },
    []
  );

  return (
    <ScrollView contentContainerStyle={styles.content} keyboardShouldPersistTaps="handled">
      <Text style={styles.hint}>
        Names, places and terms TinyDictate should recognize. Separate them with commas.
      </Text>
      <TextInput
        accessibilityLabel="My words"
        autoFocus={!settings.customWords}
        multiline
        onChangeText={setDraft}
        placeholder="Priya, Kubernetes, Bengaluru"
        placeholderTextColor={colors.textMuted}
        selectionColor={colors.accent}
        style={styles.input}
        value={draft}
      />
      <Text style={styles.hint}>Works with every speech model, offline.</Text>
    </ScrollView>
  );
}

const useStyles = makeStyles((c) => ({
  content: { paddingHorizontal: 16, paddingTop: 4, paddingBottom: 24, gap: 14 },
  hint: { color: c.textMuted, fontSize: 15, lineHeight: 21, paddingHorizontal: 4 },
  input: {
    minHeight: 160,
    borderRadius: 18,
    padding: 16,
    textAlignVertical: 'top',
    color: c.text,
    backgroundColor: c.surface,
    fontSize: 17,
    lineHeight: 26,
  },
}));
