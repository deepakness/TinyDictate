import { router } from 'expo-router';
import { ScrollView } from 'react-native';

import { Icon } from '@/components/Icon';
import { Sheet } from '@/components/Sheet';
import { Row } from '@/components/ui';
import { HINGLISH_LABEL } from '@/data/languages';
import { useAppState } from '@/state/AppState';
import { useTheme } from '@/theme';

/** Quick language switch. Adding and removing happens on the Languages tab. */
export function LanguageSheet({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { colors } = useTheme();
  const { settings, languages, installedFiles, selectLanguage } = useAppState();

  const available = languages.filter((l) => installedFiles.includes(l.packFile));
  const single = available.length === 1;
  const auto = settings.activeLanguage === 'auto' && !single;
  const check = <Icon name="checkmark" size={22} color={colors.accent} />;

  const pick = (...choice: Parameters<typeof selectLanguage>) => {
    selectLanguage(...choice);
    onClose();
  };

  return (
    <Sheet open={open} onClose={onClose} title="Dictation language">
      <ScrollView style={{ flexGrow: 0 }}>
        {available.length > 1 ? (
          <Row
            title="Auto-detect"
            detail={`Listens for your ${available.length} languages`}
            selected={auto}
            trailing={auto ? check : null}
            onPress={() => pick('auto')}
          />
        ) : null}
        {available.map((language) => {
          const active =
            single ||
            (!auto &&
              language.code === settings.activeLanguage &&
              language.packFile === settings.activePackFile);
          // The same language, written in two ways.
          const choices =
            language.code === 'hi'
              ? [
                  { title: language.label, detail: language.nativeName, hinglish: false },
                  { title: HINGLISH_LABEL, detail: 'Hindi in English letters', hinglish: true },
                ]
              : [{ title: language.label, detail: language.nativeName, hinglish: undefined }];
          return choices.map(({ title, detail, hinglish }) => {
            const selected = active && (hinglish === undefined || hinglish === settings.hinglish);
            return (
              <Row
                key={`${language.key}:${title}`}
                title={title}
                detail={detail}
                selected={selected}
                trailing={selected ? check : null}
                onPress={() => pick(language, hinglish)}
              />
            );
          });
        })}
        <Row
          icon="add"
          title="Add or remove languages"
          onPress={() => {
            onClose();
            router.navigate('/languages');
          }}
        />
      </ScrollView>
    </Sheet>
  );
}
