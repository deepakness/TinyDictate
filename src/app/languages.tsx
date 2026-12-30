import { useMemo, useState } from 'react';
import { Alert, FlatList, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { DownloadStatus } from '@/components/DownloadStatus';
import { Icon } from '@/components/Icon';
import { IconButton, Row, SearchField, Section } from '@/components/ui';
import { searchLanguages, type Language } from '@/data/languages';
import { formatBytes } from '@/data/modelCatalog';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

export default function LanguagesScreen() {
  const { colors } = useTheme();
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const { languages, installedFiles, downloads, addLanguage, removeLanguage } = useAppState();
  const [query, setQuery] = useState('');

  const others = useMemo(() => {
    const mine = new Set(languages.map((l) => l.key));
    return searchLanguages(query).filter((l) => !mine.has(l.key));
  }, [languages, query]);

  const stateOf = (language: Language) => {
    if (installedFiles.includes(language.packFile)) return 'On this phone';
    const download = downloads.find((d) => d.file === language.packFile);
    if (download?.status === 'active') return `Downloading ${Math.round(download.progress * 100)}%`;
    if (download?.status === 'queued') return 'Waiting to download';
    return 'Not downloaded yet';
  };

  const confirmRemove = (language: Language) => {
    const shared = languages.some((l) => l.key !== language.key && l.packFile === language.packFile);
    Alert.alert(
      `Remove ${language.label}?`,
      shared
        ? 'TinyDictate will stop listening for it.'
        : 'Its speech model will be deleted from this phone. You can download it again anytime.',
      [
        { text: 'Keep', style: 'cancel' },
        { text: 'Remove', style: 'destructive', onPress: () => removeLanguage(language) },
      ]
    );
  };

  return (
    <FlatList
      contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 24 }]}
      data={others}
      keyboardShouldPersistTaps="handled"
      keyExtractor={(language) => language.key}
      ListEmptyComponent={
        <Text style={styles.empty}>
          {query ? `No language matches “${query.trim()}”.` : 'You have added every language.'}
        </Text>
      }
      ListHeaderComponent={
        <View style={styles.top}>
          <SearchField
            value={query}
            onChange={setQuery}
            placeholder="Search languages"
          />
          {!query ? (
            <>
              <DownloadStatus />
              {languages.length > 0 ? (
                <Section title="Your languages">
                  {languages.map((language) => (
                    <Row
                      key={language.key}
                      title={language.label}
                      detail={stateOf(language)}
                      trailing={
                        <IconButton
                          icon="trash-outline"
                          label={`Remove ${language.label}`}
                          onPress={() => confirmRemove(language)}
                        />
                      }
                    />
                  ))}
                </Section>
              ) : null}
              <Text accessibilityRole="header" style={styles.heading}>
                Add a language
              </Text>
            </>
          ) : null}
        </View>
      }
      renderItem={({ item }) => {
        const free =
          installedFiles.includes(item.packFile) || downloads.some((d) => d.file === item.packFile);
        return (
          <View style={styles.item}>
            <Row
              title={item.label}
              detail={[item.nativeName, free ? 'No extra download' : formatBytes(item.packBytes)]
                .filter(Boolean)
                .join(' · ')}
              accessibilityLabel={`Add ${item.label}`}
              trailing={<Icon name="add" size={24} color={colors.accent} />}
              onPress={() => addLanguage(item)}
            />
          </View>
        );
      }}
    />
  );
}

const useStyles = makeStyles((c) => ({
  content: { paddingHorizontal: 16, paddingTop: 4 },
  top: { gap: 24, paddingBottom: 8 },
  heading: { color: c.textMuted, fontSize: 14, fontWeight: '500', marginLeft: 16 },
  item: { borderRadius: 14, overflow: 'hidden' },
  empty: { color: c.textMuted, fontSize: 16, textAlign: 'center', padding: 32 },
}));
