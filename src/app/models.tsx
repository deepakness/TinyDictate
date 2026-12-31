import { useMemo, useState } from 'react';
import { Alert, Pressable, ScrollView, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Icon } from '@/components/Icon';
import { Button, ProgressBar } from '@/components/ui';
import {
  filterModelsByLanguage,
  type AsrModelOption,
} from '@/data/extraModels';
import { languageLabel } from '@/data/languages';
import { formatBytes } from '@/data/modelCatalog';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

const QUICK_FILTER_CODES = ['en', 'es', 'fr', 'de', 'ru', 'zh-Hans', 'ja', 'ko', 'ar', 'hi'];

export default function ModelsScreen() {
  const { colors } = useTheme();
  const styles = useStyles();
  const insets = useSafeAreaInsets();
  const {
    deviceRamGb,
    settings,
    languages,
    installedSherpaIds,
    partialSherpaModels,
    sherpaDownloads,
    selectEngine,
    updateSettings,
    downloadSherpaModel,
    cancelSherpaDownload,
    deleteSherpaModel,
  } = useAppState();

  const partialById = useMemo(
    () => new Map(partialSherpaModels.map((m) => [m.fileName, m.sizeBytes])),
    [partialSherpaModels]
  );

  const [filterCode, setFilterCode] = useState<string>('all');

  const filterChips = useMemo(() => {
    const seen = new Set<string>();
    const list: { code: string; label: string }[] = [{ code: 'all', label: 'All' }];
    for (const lang of languages) {
      if (!seen.has(lang.code)) {
        seen.add(lang.code);
        list.push({ code: lang.code, label: lang.label });
      }
    }
    for (const code of QUICK_FILTER_CODES) {
      if (!seen.has(code)) {
        seen.add(code);
        list.push({ code, label: languageLabel(code) });
      }
    }
    return list;
  }, [languages]);

  const models = useMemo(() => filterModelsByLanguage(filterCode), [filterCode]);

  const confirmDelete = (model: AsrModelOption) => {
    Alert.alert(
      `Remove ${model.name}?`,
      `This frees ${formatBytes(model.totalBytes)} on your phone. You can download it again anytime.`,
      [
        { text: 'Keep', style: 'cancel' },
        { text: 'Remove', style: 'destructive', onPress: () => deleteSherpaModel(model.id) },
      ]
    );
  };

  return (
    <ScrollView contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 28 }]}>
      <Text style={styles.intro}>
        TinyASR is the fastest default for the keyboard. Download optional models below for higher
        accuracy in specific languages or long audio files.
      </Text>

      <ScrollView
        horizontal
        showsHorizontalScrollIndicator={false}
        contentContainerStyle={styles.filters}
      >
        {filterChips.map((chip) => {
          const active = chip.code === filterCode;
          return (
            <Pressable
              key={chip.code}
              accessibilityRole="button"
              accessibilityState={{ selected: active }}
              onPress={() => setFilterCode(chip.code)}
              style={[styles.filterChip, active && styles.filterChipActive]}
            >
              <Text style={[styles.filterText, active && styles.filterTextActive]}>
                {chip.label}
              </Text>
            </Pressable>
          );
        })}
      </ScrollView>

      <View style={styles.list}>
        {models.map((model) => {
          const isTiny = model.backend === 'tinyasr';
          const installed = isTiny || installedSherpaIds.includes(model.id);
          const partialBytes = isTiny ? undefined : partialById.get(model.id);
          const isActive = settings.activeEngine === model.id;
          const isFileOnly = settings.fileEngine === model.id && !isActive;
          const dl = sherpaDownloads[model.id];
          const ramTight = model.recommendedMinRamGb > deviceRamGb;

          return (
            <View key={model.id} style={[styles.card, isActive && styles.cardActive]}>
              <View style={styles.cardHeader}>
                <View style={styles.cardTitleWrap}>
                  <Text style={styles.cardTitle}>{model.name}</Text>
                  <Text style={styles.cardMeta}>
                    {model.provider} · {model.languageSummary}
                  </Text>
                </View>
                {isActive ? (
                  <View style={styles.activeTag}>
                    <Icon name="checkmark-circle" size={16} color={colors.accent} />
                    <Text style={styles.activeTagText}>Active</Text>
                  </View>
                ) : null}
              </View>

              <Text style={styles.summary}>{model.summary}</Text>

              <View style={styles.badges}>
                <Badge label={`Speed: ${model.speed}`} />
                <Badge label={`Accuracy: ${model.accuracy}`} />
                <Badge label={isTiny ? '~35 MB/pack' : formatBytes(model.totalBytes)} />
                <Badge label={model.mode} />
                {model.builtInAutoDetect ? <Badge label="Built-in auto-detect" accent /> : null}
              </View>

              {ramTight ? (
                <Text style={styles.warning}>
                  Best on {model.recommendedMinRamGb} GB+ RAM (this phone has ~{deviceRamGb} GB).
                  Recommended for audio files rather than the voice keyboard.
                </Text>
              ) : null}

              {dl ? (
                <View style={styles.dlBox}>
                  {dl.status === 'active' ? (
                    <>
                      <View style={styles.dlRow}>
                        <Text style={styles.dlText}>
                          Downloading {Math.round(dl.progress * 100)}% ·{' '}
                          {formatBytes(dl.downloadedBytes)} / {formatBytes(dl.totalBytes)}
                        </Text>
                        <Pressable onPress={() => cancelSherpaDownload(model.id)}>
                          <Text style={styles.cancelText}>Cancel</Text>
                        </Pressable>
                      </View>
                      <ProgressBar value={dl.progress} />
                    </>
                  ) : (
                    <View style={styles.dlRow}>
                      <Text style={styles.errorText}>{dl.error ?? 'Download failed'}</Text>
                      <Pressable onPress={() => downloadSherpaModel(model.id)}>
                        <Text style={styles.retryText}>Retry</Text>
                      </Pressable>
                      {partialBytes ? (
                        <Pressable onPress={() => deleteSherpaModel(model.id)}>
                          <Text style={styles.cancelText}>Remove</Text>
                        </Pressable>
                      ) : null}
                    </View>
                  )}
                </View>
              ) : installed ? (
                <View style={styles.actions}>
                  {!isActive ? (
                    <Pressable
                      accessibilityRole="button"
                      onPress={() => selectEngine(model.id)}
                      style={styles.primaryAction}
                    >
                      <Text style={styles.primaryActionText}>Use everywhere</Text>
                    </Pressable>
                  ) : null}
                  {!isTiny ? (
                    <Pressable
                      accessibilityRole="button"
                      onPress={() =>
                        updateSettings({ fileEngine: isFileOnly ? 'auto' : model.id })
                      }
                      style={styles.secondaryAction}
                    >
                      <Text style={styles.secondaryActionText}>
                        {isFileOnly ? 'File default ✓' : 'Files only'}
                      </Text>
                    </Pressable>
                  ) : null}
                  {!isTiny ? (
                    <Pressable
                      accessibilityRole="button"
                      accessibilityLabel={`Remove ${model.name}`}
                      onPress={() => confirmDelete(model)}
                      style={styles.deleteAction}
                    >
                      <Icon name="trash-outline" size={18} color={colors.danger} />
                    </Pressable>
                  ) : null}
                </View>
              ) : partialBytes ? (
                <View style={styles.dlBox}>
                  <Text style={styles.dlText}>
                    Partial download on phone ({formatBytes(partialBytes)} of {formatBytes(model.totalBytes)})
                  </Text>
                  <View style={styles.actions}>
                    <Pressable
                      accessibilityRole="button"
                      onPress={() => downloadSherpaModel(model.id)}
                      style={styles.primaryAction}
                    >
                      <Text style={styles.primaryActionText}>Resume download</Text>
                    </Pressable>
                    <Pressable
                      accessibilityRole="button"
                      accessibilityLabel={`Remove partial files for ${model.name}`}
                      onPress={() => deleteSherpaModel(model.id)}
                      style={styles.deleteAction}
                    >
                      <Icon name="trash-outline" size={18} color={colors.danger} />
                    </Pressable>
                  </View>
                </View>
              ) : (
                <View style={styles.downloadBtnWrap}>
                  <Button
                    label={`Download ${formatBytes(model.totalBytes)}`}
                    onPress={() => downloadSherpaModel(model.id)}
                  />
                </View>
              )}
            </View>
          );
        })}
      </View>
    </ScrollView>
  );
}

function Badge({ label, accent = false }: { label: string; accent?: boolean }) {
  const styles = useStyles();
  return (
    <View style={[styles.badge, accent && styles.badgeAccent]}>
      <Text style={[styles.badgeText, accent && styles.badgeTextAccent]}>{label}</Text>
    </View>
  );
}

const useStyles = makeStyles((c) => ({
  content: { paddingHorizontal: 16, paddingTop: 8, gap: 16 },
  intro: { color: c.textMuted, fontSize: 15, lineHeight: 22, paddingHorizontal: 4 },
  filters: { gap: 8, paddingHorizontal: 2, paddingVertical: 2 },
  filterChip: {
    height: 36,
    paddingHorizontal: 14,
    borderRadius: 18,
    backgroundColor: c.sunken,
    alignItems: 'center',
    justifyContent: 'center',
  },
  filterChipActive: { backgroundColor: c.accent },
  filterText: { color: c.textMuted, fontSize: 14, fontWeight: '500' },
  filterTextActive: { color: c.onAccent },
  list: { gap: 12 },
  card: {
    backgroundColor: c.surface,
    borderRadius: 18,
    padding: 16,
    gap: 10,
    borderWidth: 1,
    borderColor: 'transparent',
  },
  cardActive: { borderColor: c.accent },
  cardHeader: { flexDirection: 'row', alignItems: 'flex-start', gap: 10 },
  cardTitleWrap: { flex: 1, gap: 2 },
  cardTitle: { color: c.text, fontSize: 16, fontWeight: '600' },
  cardMeta: { color: c.textMuted, fontSize: 13 },
  activeTag: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    backgroundColor: c.accentSoft,
    paddingHorizontal: 10,
    paddingVertical: 4,
    borderRadius: 12,
  },
  activeTagText: { color: c.accent, fontSize: 12, fontWeight: '600' },
  summary: { color: c.textMuted, fontSize: 14, lineHeight: 20 },
  badges: { flexDirection: 'row', flexWrap: 'wrap', gap: 6 },
  badge: {
    backgroundColor: c.sunken,
    paddingHorizontal: 10,
    paddingVertical: 4,
    borderRadius: 10,
  },
  badgeAccent: { backgroundColor: c.accentSoft },
  badgeText: { color: c.textMuted, fontSize: 12, fontWeight: '500' },
  badgeTextAccent: { color: c.accent },
  warning: {
    color: c.danger,
    backgroundColor: c.dangerSoft,
    padding: 10,
    borderRadius: 12,
    fontSize: 13,
    lineHeight: 18,
  },
  dlBox: { gap: 8, paddingTop: 2 },
  dlRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8 },
  dlText: { color: c.textMuted, fontSize: 13, flex: 1 },
  cancelText: { color: c.danger, fontSize: 13, fontWeight: '600' },
  errorText: { color: c.danger, fontSize: 13, flex: 1 },
  retryText: { color: c.accent, fontSize: 13, fontWeight: '600' },
  actions: { flexDirection: 'row', alignItems: 'center', gap: 8, paddingTop: 4 },
  primaryAction: {
    height: 38,
    paddingHorizontal: 16,
    borderRadius: 19,
    backgroundColor: c.accent,
    alignItems: 'center',
    justifyContent: 'center',
  },
  primaryActionText: { color: c.onAccent, fontSize: 14, fontWeight: '600' },
  secondaryAction: {
    height: 38,
    paddingHorizontal: 14,
    borderRadius: 19,
    backgroundColor: c.sunken,
    alignItems: 'center',
    justifyContent: 'center',
  },
  secondaryActionText: { color: c.text, fontSize: 14, fontWeight: '500' },
  deleteAction: {
    marginLeft: 'auto',
    width: 38,
    height: 38,
    borderRadius: 19,
    backgroundColor: c.dangerSoft,
    alignItems: 'center',
    justifyContent: 'center',
  },
  downloadBtnWrap: { paddingTop: 4 },
}));
