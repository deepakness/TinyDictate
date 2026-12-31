import { router } from 'expo-router';
import { Modal, Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Icon } from '@/components/Icon';
import { Row } from '@/components/ui';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

/** Quick language switch. Adding and removing happens on the Languages screen. */
export function LanguageSheet({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { colors } = useTheme();
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const { settings, languages, installedFiles, selectLanguage } = useAppState();

  const available = languages.filter((l) => installedFiles.includes(l.packFile));
  const single = available.length === 1;
  const auto = settings.activeLanguage === 'auto' && !single;
  const check = <Icon name="checkmark" size={22} color={colors.accent} />;

  const pick = (choice: Parameters<typeof selectLanguage>[0]) => {
    selectLanguage(choice);
    onClose();
  };

  return (
    <Modal
      animationType="fade"
      navigationBarTranslucent
      onRequestClose={onClose}
      statusBarTranslucent
      transparent
      visible={open}
    >
      <View style={styles.backdrop}>
        <Pressable
          accessibilityLabel="Close"
          accessibilityRole="button"
          onPress={onClose}
          style={StyleSheet.absoluteFill}
        />
        <View style={[styles.sheet, { paddingBottom: insets.bottom + 12 }]}>
          <Text accessibilityRole="header" style={styles.title}>
            Dictation language
          </Text>
          <ScrollView style={styles.list}>
            {available.length > 1 ? (
              <Row
                title="Auto-detect"
                detail={`Detects only across your ${available.length} chosen languages`}
                selected={auto}
                trailing={auto ? check : null}
                onPress={() => pick('auto')}
              />
            ) : null}
            {available.map((language) => {
              const selected =
                single ||
                (!auto &&
                  language.code === settings.activeLanguage &&
                  language.packFile === settings.activePackFile);
              return (
                <Row
                  key={language.key}
                  title={language.label}
                  detail={language.nativeName}
                  selected={selected}
                  trailing={selected ? check : null}
                  onPress={() => pick(language)}
                />
              );
            })}
            <Row
              icon="add"
              title="Add or remove languages"
              onPress={() => {
                onClose();
                router.push('/languages');
              }}
            />
            <Row
              icon="hardware-chip-outline"
              title="Choose speech model"
              onPress={() => {
                onClose();
                router.push('/models');
              }}
            />
          </ScrollView>
        </View>
      </View>
    </Modal>
  );
}

const useStyles = makeStyles((c) => ({
  backdrop: { flex: 1, justifyContent: 'flex-end', backgroundColor: c.scrim },
  sheet: {
    maxHeight: '75%',
    backgroundColor: c.surface,
    borderTopLeftRadius: 28,
    borderTopRightRadius: 28,
    paddingTop: 22,
    paddingHorizontal: 8,
  },
  title: { color: c.text, fontSize: 20, fontWeight: '600', paddingHorizontal: 16, paddingBottom: 10 },
  list: { flexGrow: 0 },
}));
