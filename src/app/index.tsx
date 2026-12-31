import { getNativeModule } from '@native';
import { Redirect, router } from 'expo-router';
import { useEffect, useRef, useState } from 'react';
import { Pressable, ScrollView, Share, Text, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { DownloadStatus } from '@/components/DownloadStatus';
import { Icon, type IconName } from '@/components/Icon';
import { LanguageSheet } from '@/components/LanguageSheet';
import { MicDock } from '@/components/MicDock';
import { Chevron, IconButton, Row } from '@/components/ui';
import { findAsrModel } from '@/data/extraModels';
import { languageLabel } from '@/data/languages';
import { requestMicrophone } from '@/data/permissions';
import { useAppState } from '@/state/AppState';
import { useDictation } from '@/state/useDictation';
import { makeStyles, useTheme } from '@/theme';

export default function DictateScreen() {
  const { settings } = useAppState();
  if (!settings.onboardingCompleted) return <Redirect href="/onboarding" />;
  return <Dictate />;
}

function Dictate() {
  const { colors } = useTheme();
  const styles = useStyles();
  const { settings, setup, languages, canDictate, downloads, refresh } = useAppState();
  const dictation = useDictation(settings);
  const [sheetOpen, setSheetOpen] = useState(false);
  const [copied, setCopied] = useState(false);
  const scroll = useRef<React.ComponentRef<typeof ScrollView>>(null);

  const { confirmed, partial, isActive } = dictation;
  const hasText = Boolean(confirmed || partial);
  const auto = settings.activeLanguage === 'auto';

  useEffect(() => {
    if (!copied) return;
    const timer = setTimeout(() => setCopied(false), 1600);
    return () => clearTimeout(timer);
  }, [copied]);

  const languageName = () => {
    if (languages.length === 1) return languages[0].label;
    if (!auto) return languageLabel(settings.activeLanguage);
    return dictation.detected ? `Auto · ${languageLabel(dictation.detected)}` : 'Auto-detect';
  };

  const onMic = async () => {
    if (dictation.status === 'loading') return dictation.cancel();
    if (isActive) return dictation.stop();
    if (!canDictate) return router.push('/languages');
    if (!setup?.micGranted) {
      const granted = await requestMicrophone();
      await refresh();
      if (!granted) return;
    }
    dictation.start();
  };

  return (
    <SafeAreaView style={styles.screen}>
      <View style={styles.header}>
        <View style={styles.chipClip}>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`Dictation language: ${languageName()}`}
            android_ripple={{ color: colors.ripple }}
            disabled={isActive}
            onPress={() => (languages.length > 0 ? setSheetOpen(true) : router.push('/languages'))}
            style={styles.chip}
          >
            <Text numberOfLines={1} style={styles.chipText}>
              {languageName()}
            </Text>
            <Icon name="chevron-down" size={16} color={colors.textMuted} />
          </Pressable>
        </View>
        <View style={styles.headerActions}>
          <IconButton
            icon="document-text-outline"
            label="Transcribe audio file"
            onPress={() => router.push('/transcribe')}
          />
          <IconButton icon="settings-outline" label="Settings" onPress={() => router.push('/settings')} />
        </View>
      </View>

      <ScrollView
        ref={scroll}
        contentContainerStyle={[styles.content, !hasText && styles.contentEmpty]}
        onContentSizeChange={() => isActive && scroll.current?.scrollToEnd({ animated: true })}
        style={styles.flex}
      >
        {downloads.length > 0 ? <DownloadStatus /> : null}
        {setup && !setup.imeEnabled && !isActive ? (
          <View style={styles.card}>
            <Row
              icon="keyboard"
              title="Speak in every app"
              detail="Turn on the TinyDictate keyboard"
              trailing={<Chevron />}
              onPress={() => router.push({ pathname: '/onboarding', params: { from: 'keyboard' } })}
            />
          </View>
        ) : null}

        {hasText ? (
          <Text selectable style={styles.note}>
            {confirmed}
            <Text style={styles.partial}>
              {confirmed && partial && !partial.startsWith(' ') ? ' ' : ''}
              {partial}
            </Text>
          </Text>
        ) : (
          <View style={styles.empty}>
            <Text style={styles.emptyTitle}>
              {dictation.status === 'idle' ? 'Say what’s on your mind' : 'I’m listening'}
            </Text>
            <Text style={styles.emptyText}>
              Your words appear here. Nothing you say leaves this phone.
              {settings.activeEngine !== 'tinyasr'
                ? `\nUsing ${findAsrModel(settings.activeEngine)?.name ?? settings.activeEngine}.`
                : ''}
            </Text>
          </View>
        )}
        {dictation.error ? <Text style={styles.error}>{dictation.error}</Text> : null}
      </ScrollView>

      <View style={styles.dock}>
        <MicDock status={dictation.status} onPress={onMic} />
        <View style={styles.actions}>
          {isActive ? (
            <Action icon="close" label="Cancel" onPress={dictation.cancel} />
          ) : hasText ? (
            <>
              <Action
                icon={copied ? 'checkmark' : 'copy-outline'}
                label={copied ? 'Copied' : 'Copy'}
                onPress={() => {
                  getNativeModule().copyToClipboard(confirmed);
                  setCopied(true);
                }}
              />
              <Action
                icon="share-outline"
                label="Share"
                onPress={() => Share.share({ message: confirmed })}
              />
              <Action icon="trash-outline" label="Clear" onPress={dictation.clear} />
            </>
          ) : null}
        </View>
      </View>

      <LanguageSheet open={sheetOpen} onClose={() => setSheetOpen(false)} />
    </SafeAreaView>
  );
}

function Action({ icon, label, onPress }: { icon: IconName; label: string; onPress: () => void }) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <View style={styles.actionClip}>
      <Pressable
        accessibilityRole="button"
        android_ripple={{ color: colors.ripple }}
        onPress={onPress}
        style={styles.action}
      >
        <Icon name={icon} size={18} color={colors.text} />
        <Text style={styles.actionText}>{label}</Text>
      </Pressable>
    </View>
  );
}

const useStyles = makeStyles((c) => ({
  screen: { flex: 1, backgroundColor: c.background },
  flex: { flex: 1 },
  header: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingLeft: 20,
    paddingRight: 10,
    height: 60,
  },
  headerActions: { flexDirection: 'row', alignItems: 'center' },
  chipClip: { flexShrink: 1, borderRadius: 20, overflow: 'hidden', backgroundColor: c.sunken },
  chip: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    height: 40,
    paddingLeft: 16,
    paddingRight: 12,
  },
  chipText: { flexShrink: 1, color: c.text, fontSize: 15, fontWeight: '500' },
  content: { padding: 20, gap: 20 },
  contentEmpty: { flexGrow: 1 },
  card: { borderRadius: 18, overflow: 'hidden', backgroundColor: c.surface, paddingVertical: 4 },
  note: { color: c.text, fontSize: 22, lineHeight: 33 },
  partial: { color: c.textMuted },
  empty: { flex: 1, justifyContent: 'center', gap: 10, paddingBottom: 24 },
  emptyTitle: { color: c.text, fontSize: 28, lineHeight: 35, fontWeight: '600', textAlign: 'center' },
  emptyText: {
    alignSelf: 'center',
    maxWidth: 280,
    color: c.textMuted,
    fontSize: 16,
    lineHeight: 23,
    textAlign: 'center',
  },
  error: {
    color: c.danger,
    backgroundColor: c.dangerSoft,
    borderRadius: 14,
    padding: 14,
    fontSize: 15,
    lineHeight: 21,
  },
  dock: { paddingHorizontal: 20, paddingBottom: 12, gap: 14 },
  actions: { height: 44, flexDirection: 'row', justifyContent: 'center', gap: 8 },
  actionClip: { borderRadius: 22, overflow: 'hidden', backgroundColor: c.sunken },
  action: { height: 44, flexDirection: 'row', alignItems: 'center', gap: 8, paddingHorizontal: 18 },
  actionText: { color: c.text, fontSize: 15, fontWeight: '500' },
}));
