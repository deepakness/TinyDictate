import { router } from 'expo-router';
import { useMemo, useState } from 'react';
import { FlatList, KeyboardAvoidingView, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { LanguageOption } from '@/components/LanguageOption';
import { Button, SearchField } from '@/components/ui';
import {
  ALL_LANGUAGES,
  POPULAR_LANGUAGES,
  downloadSizeLabel,
  findLanguage,
  missingDownloads,
  searchLanguages,
  totalBytes,
} from '@/data/languages';
import { formatBytes } from '@/data/modelCatalog';
import { useAppState } from '@/state/AppState';
import { makeStyles } from '@/theme';

export default function AddLanguagesScreen() {
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const { languages, installedFiles, downloads, setLanguages } = useAppState();
  const [query, setQuery] = useState('');
  const [selected, setSelected] = useState<string[]>([]);

  const shown = useMemo(() => {
    const mine = new Set(languages.map((l) => l.key));
    const all = query.trim()
      ? searchLanguages(query)
      : [...new Set([...POPULAR_LANGUAGES, ...ALL_LANGUAGES])];
    return all.filter((l) => !mine.has(l.key));
  }, [languages, query]);

  // Files that are here or on their way cost nothing more.
  const covered = useMemo(
    () => [
      ...installedFiles,
      ...downloads.filter((d) => d.status !== 'failed').map((d) => d.file),
    ],
    [downloads, installedFiles]
  );
  const chosenPacks = selected.map((key) => findLanguage(key)?.packFile);
  const bytes = totalBytes(missingDownloads(selected, covered));
  const count = selected.length === 1 ? '1 language' : `${selected.length} languages`;

  const toggle = (key: string) =>
    setSelected((keys) => (keys.includes(key) ? keys.filter((k) => k !== key) : [...keys, key]));

  const add = () => {
    setLanguages([...languages.map((l) => l.key), ...selected]);
    if (router.canGoBack()) router.back();
    else router.replace('/languages');
  };

  return (
    <KeyboardAvoidingView
      behavior="padding"
      keyboardVerticalOffset={insets.top + 56}
      style={styles.screen}
    >
      <View style={styles.search}>
        <SearchField
          value={query}
          onChange={setQuery}
          placeholder="Search languages"
        />
      </View>
      <FlatList
        contentContainerStyle={styles.list}
        data={shown}
        extraData={selected}
        keyboardShouldPersistTaps="handled"
        keyExtractor={(language) => language.key}
        ListEmptyComponent={
          <Text style={styles.empty}>
            {query.trim()
              ? `No language matches “${query.trim()}”.`
              : 'You have added every language.'}
          </Text>
        }
        renderItem={({ item }) => {
          const isSelected = selected.includes(item.key);
          return (
            <LanguageOption
              language={item}
              size={downloadSizeLabel(item, isSelected ? covered : [...covered, ...chosenPacks])}
              selected={isSelected}
              onPress={() => toggle(item.key)}
            />
          );
        }}
        style={styles.screen}
      />
      <View style={[styles.footer, { paddingBottom: insets.bottom + 12 }]}>
        <Button
          disabled={selected.length === 0}
          label={
            selected.length === 0
              ? 'Choose the languages you speak'
              : bytes > 0
                ? `Download ${count} · ${formatBytes(bytes)}`
                : `Add ${count}`
          }
          onPress={add}
        />
      </View>
    </KeyboardAvoidingView>
  );
}

const useStyles = makeStyles((c) => ({
  screen: { flex: 1 },
  search: { paddingHorizontal: 16, paddingTop: 4, paddingBottom: 10 },
  list: { paddingHorizontal: 12, paddingBottom: 12, gap: 4 },
  empty: { color: c.textMuted, fontSize: 16, textAlign: 'center', padding: 32 },
  footer: { paddingHorizontal: 16, paddingTop: 12 },
}));
