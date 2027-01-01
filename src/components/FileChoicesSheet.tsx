import { useState } from 'react';
import { ScrollView, Text, View } from 'react-native';

import { Icon } from '@/components/Icon';
import { Sheet } from '@/components/Sheet';
import { Button, Row } from '@/components/ui';
import { TINYASR_MODEL, findAsrModel, modelSupportsLanguage, modelUsedForAuto } from '@/data/extraModels';
import { engineLabel } from '@/data/quality';
import { useAppState } from '@/state/AppState';
import type { FileChoices } from '@/state/FileJobs';
import { makeStyles, useTheme } from '@/theme';

/** Language and quality for one file. Applying them starts the file again. */
export function FileChoicesSheet({
  open,
  choices,
  engineUsed,
  onClose,
  onApply,
}: {
  open: boolean;
  choices: FileChoices;
  engineUsed: string;
  onClose: () => void;
  onApply: (choices: FileChoices) => void;
}) {
  return (
    <Sheet open={open} onClose={onClose} title="Transcribe differently">
      <Choices choices={choices} engineUsed={engineUsed} onApply={onApply} />
    </Sheet>
  );
}

function Choices({
  choices,
  engineUsed,
  onApply,
}: {
  choices: FileChoices;
  engineUsed: string;
  onApply: (choices: FileChoices) => void;
}) {
  const { colors } = useTheme();
  const styles = useStyles();
  const { languages, installedFiles, installedSherpaIds } = useAppState();
  const [language, setLanguage] = useState(choices.language);
  const [packFile, setPackFile] = useState(choices.packFile);
  // Unknown until the file has started. It then stays as it was unless one is picked.
  const [engine, setEngine] = useState(engineUsed);

  const available = languages.filter((l) => installedFiles.includes(l.packFile));
  const engines = [TINYASR_MODEL.id, ...installedSherpaIds].filter((id) => {
    const model = findAsrModel(id);
    if (!model) return false;
    return language === 'auto'
      ? modelUsedForAuto(model, languages.map((l) => l.code))
      : modelSupportsLanguage(model, language);
  });
  const chosenEngine = !engine || engines.includes(engine) ? engine : TINYASR_MODEL.id;
  const check = <Icon name="checkmark" size={22} color={colors.accent} />;

  return (
    <>
      <ScrollView style={styles.list}>
        <Text accessibilityRole="header" style={styles.heading}>
          Language
        </Text>
        <Row
          title="Auto-detect"
          detail="Follows the speakers between your languages"
          selected={language === 'auto'}
          trailing={language === 'auto' ? check : null}
          onPress={() => {
            setLanguage('auto');
            setPackFile(null);
          }}
        />
        {available.map((l) => {
          const selected = language === l.code && packFile === l.packFile;
          return (
            <Row
              key={l.key}
              title={l.label}
              selected={selected}
              trailing={selected ? check : null}
              onPress={() => {
                setLanguage(l.code);
                setPackFile(l.packFile);
              }}
            />
          );
        })}
        <Text accessibilityRole="header" style={styles.heading}>
          Quality
        </Text>
        {engines.map((id) => (
          <Row
            key={id}
            title={engineLabel(id)}
            detail={id === TINYASR_MODEL.id ? undefined : 'Slower, more accurate'}
            selected={id === chosenEngine}
            trailing={id === chosenEngine ? check : null}
            onPress={() => setEngine(id)}
          />
        ))}
        {engines.length === 1 ? (
          <Text style={styles.note}>Download more accurate ones in Settings, under Speech models.</Text>
        ) : null}
      </ScrollView>
      <View style={styles.footer}>
        <Button
          label="Start again from the beginning"
          onPress={() => onApply({ engine: chosenEngine || choices.engine, language, packFile })}
        />
      </View>
    </>
  );
}

const useStyles = makeStyles((c) => ({
  list: { flexGrow: 0, flexShrink: 1 },
  heading: { color: c.textMuted, fontSize: 14, fontWeight: '500', paddingHorizontal: 16, paddingTop: 8 },
  note: { color: c.textMuted, fontSize: 14, paddingHorizontal: 16, paddingBottom: 8 },
  footer: { paddingHorizontal: 12, paddingTop: 10 },
}));
