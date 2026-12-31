import { getNativeModule, isNativeModuleAvailable } from '@native';
import { router, useLocalSearchParams } from 'expo-router';
import { useEffect, useMemo, useState, type ReactNode } from 'react';
import {
  BackHandler,
  FlatList,
  Image,
  KeyboardAvoidingView,
  Pressable,
  ScrollView,
  Text,
  TextInput,
  View,
} from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { DownloadStatus } from '@/components/DownloadStatus';
import { Icon, type IconName } from '@/components/Icon';
import { Button, IconButton, SearchField } from '@/components/ui';
import {
  TINYASR_MODEL,
  filterModelsByLanguage,
  type AsrModelOption,
} from '@/data/extraModels';
import {
  ALL_LANGUAGES,
  POPULAR_LANGUAGES,
  findLanguage,
  missingDownloads,
  searchLanguages,
  suggestLanguages,
  totalBytes,
  type Language,
} from '@/data/languages';
import { formatBytes } from '@/data/modelCatalog';
import { requestMicrophone } from '@/data/permissions';
import { useAppState } from '@/state/AppState';
import { makeStyles, useTheme } from '@/theme';

const STEPS = ['welcome', 'languages', 'model', 'microphone', 'keyboard', 'try'] as const;
type Step = (typeof STEPS)[number];

/**
 * First-run setup. Speech models download in the background while the person goes through the
 * Android permissions, and steps that are already done are skipped.
 */
export default function OnboardingScreen() {
  const { from } = useLocalSearchParams<{ from?: Step }>();
  const start = from && STEPS.includes(from) ? from : 'welcome';
  const { setup, settings, refresh, updateSettings } = useAppState();
  const [step, setStep] = useState<Step>(start);

  const leave = () => {
    if (router.canGoBack()) router.back();
    else router.replace('/');
  };
  const finish = async () => {
    await updateSettings({ onboardingCompleted: true });
    leave();
  };

  const isDone = (candidate: Step) =>
    (candidate === 'microphone' && setup?.micGranted) || (candidate === 'keyboard' && setup?.imeEnabled);
  const next = () => {
    const following = STEPS.slice(STEPS.indexOf(step) + 1).find((s) => !isDone(s));
    if (following) setStep(following);
  };
  const back = () => {
    const previous = STEPS.slice(STEPS.indexOf(start), STEPS.indexOf(step)).findLast((s) => !isDone(s));
    if (previous) setStep(previous);
    else if (settings.onboardingCompleted) leave();
    else return false;
    return true;
  };

  useEffect(() => {
    const subscription = BackHandler.addEventListener('hardwareBackPress', back);
    return () => subscription.remove();
  });

  // The keyboard is switched on and selected in system UI, which does not notify the app.
  const watching = step === 'keyboard' || step === 'try';
  useEffect(() => {
    if (!watching) return;
    const timer = setInterval(refresh, 1000);
    return () => clearInterval(timer);
  }, [refresh, watching]);

  const props: StepProps = { onNext: next, onFinish: finish };
  const showBack = step !== 'welcome' || settings.onboardingCompleted;
  const progress = STEPS.indexOf(step);

  return (
    <Page
      header={
        <>
          {showBack ? (
            <IconButton icon="arrow-back" label="Back" onPress={back} />
          ) : (
            <View style={{ width: 44 }} />
          )}
          {step !== 'welcome' ? <Dots count={STEPS.length - 1} current={progress - 1} /> : null}
          <View style={{ width: 44 }} />
        </>
      }
    >
      {step === 'welcome' ? <Welcome {...props} /> : null}
      {step === 'languages' ? <ChooseLanguages {...props} /> : null}
      {step === 'model' ? <ChooseModel {...props} /> : null}
      {step === 'microphone' ? <Microphone {...props} /> : null}
      {step === 'keyboard' ? <EnableKeyboard {...props} /> : null}
      {step === 'try' ? <TryIt {...props} /> : null}
    </Page>
  );
}

interface StepProps {
  onNext: () => void;
  onFinish: () => void;
}

function Welcome({ onNext }: StepProps) {
  const styles = useStyles();
  return (
    <>
      <ScrollView contentContainerStyle={styles.welcome}>
        <Image source={require('../../assets/icon.png')} style={styles.logo} />
        <Text accessibilityRole="header" style={styles.hero}>
          Type with your voice, in any app
        </Text>
        <View style={styles.promises}>
          <PromiseLine icon="lock-closed-outline" text="Private. Your voice never leaves this phone." />
          <PromiseLine icon="airplane-outline" text="Works offline, even in airplane mode." />
          <PromiseLine icon="language-outline" text="Understands 75 languages." />
        </View>
      </ScrollView>
      <Footer>
        <Button label="Get started" onPress={onNext} />
      </Footer>
    </>
  );
}

function PromiseLine({ icon, text }: { icon: IconName; text: string }) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <View style={styles.promise}>
      <Icon name={icon} size={22} color={colors.accent} />
      <Text style={styles.promiseText}>{text}</Text>
    </View>
  );
}

function ChooseLanguages({ onNext }: StepProps) {
  const styles = useStyles();
  const { languages, installedFiles, setLanguages } = useAppState();
  const [query, setQuery] = useState('');
  const [initial] = useState(() =>
    languages.length > 0
      ? languages.map((l) => l.key)
      : suggestLanguages(isNativeModuleAvailable ? getNativeModule().getDeviceLanguages() : [])
  );
  const [selected, setSelected] = useState(initial);

  // The order stays put while selecting: what was suggested, then popular, then everything else.
  const shown = useMemo(() => {
    if (query.trim()) return searchLanguages(query);
    const first = initial.map(findLanguage).filter((l): l is Language => Boolean(l));
    return [...new Set([...first, ...POPULAR_LANGUAGES, ...ALL_LANGUAGES])];
  }, [initial, query]);

  const toggle = (key: string) =>
    setSelected((keys) => (keys.includes(key) ? keys.filter((k) => k !== key) : [...keys, key]));

  const bytes = totalBytes(missingDownloads(selected, installedFiles));

  return (
    <>
      <View style={styles.intro}>
        <Title text="Which languages do you speak?" />
        <Body text="Pick the ones you use. Auto-detect checks only your chosen languages, never all 75." />
        <SearchField
          value={query}
          onChange={setQuery}
          placeholder="Search languages"
        />
      </View>
      <FlatList
        contentContainerStyle={styles.languageList}
        data={shown}
        extraData={selected}
        keyboardShouldPersistTaps="handled"
        keyExtractor={(language) => language.key}
        ListEmptyComponent={<Body text={`No language matches “${query.trim()}”.`} />}
        renderItem={({ item }) => (
          <LanguageOption
            language={item}
            selected={selected.includes(item.key)}
            onPress={() => toggle(item.key)}
          />
        )}
        style={styles.flex}
      />
      <Footer>
        <Button
          disabled={selected.length === 0}
          label={bytes > 0 && selected.length > 0 ? `Download ${formatBytes(bytes)}` : 'Continue'}
          onPress={() => {
            setLanguages(selected);
            onNext();
          }}
        />
      </Footer>
    </>
  );
}

function LanguageOption({
  language,
  selected,
  onPress,
}: {
  language: Language;
  selected: boolean;
  onPress: () => void;
}) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <Pressable
      accessibilityRole="checkbox"
      accessibilityState={{ checked: selected }}
      onPress={onPress}
      style={[styles.language, selected && styles.languageSelected]}
    >
      <View style={styles.flex}>
        <Text style={styles.languageName}>{language.label}</Text>
        {language.nativeName ? <Text style={styles.languageNative}>{language.nativeName}</Text> : null}
      </View>
      <Icon
        name={selected ? 'checkmark-circle' : 'ellipse-outline'}
        size={24}
        color={selected ? colors.accent : colors.border}
      />
    </Pressable>
  );
}

function ChooseModel({ onNext }: StepProps) {
  const { colors } = useTheme();
  const styles = useStyles();
  const {
    deviceRamGb,
    languages,
    settings,
    installedSherpaIds,
    selectEngine,
    downloadSherpaModel,
  } = useAppState();
  const [filterCode, setFilterCode] = useState<string>(() => languages[0]?.code ?? 'all');
  const [userChangedFilter, setUserChangedFilter] = useState(false);
  const [pickedId, setPickedId] = useState<string>(settings.activeEngine || TINYASR_MODEL.id);

  const effectiveFilter =
    !userChangedFilter && filterCode === 'all' && languages.length > 0
      ? languages[0].code
      : filterCode;

  const filterChips = useMemo(() => {
    const items = languages.map((l) => ({ code: l.code, label: l.label }));
    return [...items, { code: 'all', label: 'All models' }];
  }, [languages]);

  const options = useMemo(() => filterModelsByLanguage(effectiveFilter), [effectiveFilter]);
  const pickedModel = options.find((m) => m.id === pickedId) ?? TINYASR_MODEL;

  const selectFilter = (code: string) => {
    setUserChangedFilter(true);
    setFilterCode(code);
    const nextOptions = filterModelsByLanguage(code);
    if (!nextOptions.some((m) => m.id === pickedId)) {
      setPickedId(TINYASR_MODEL.id);
    }
  };

  const confirm = async () => {
    const targetId = pickedModel.id;
    await selectEngine(targetId);
    if (targetId !== TINYASR_MODEL.id && !installedSherpaIds.includes(targetId)) {
      downloadSherpaModel(targetId);
    }
    onNext();
  };

  return (
    <>
      <View style={styles.intro}>
        <Title text="Choose a speech model" />
        <Body text="TinyASR is already downloading as the fast default. You can also pick a specialized model for your language." />
        <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.filterRow}>
          {filterChips.map((chip) => {
            const active = chip.code === effectiveFilter;
            return (
              <Pressable
                key={chip.code}
                onPress={() => selectFilter(chip.code)}
                style={[styles.filterChip, active && styles.filterChipActive]}
              >
                <Text style={[styles.filterChipText, active && styles.filterChipTextActive]}>
                  {chip.label}
                </Text>
              </Pressable>
            );
          })}
        </ScrollView>
      </View>

      <FlatList
        contentContainerStyle={styles.modelList}
        data={options}
        extraData={pickedId}
        keyExtractor={(m) => m.id}
        renderItem={({ item }) => (
          <OnboardingModelCard
            model={item}
            deviceRamGb={deviceRamGb}
            selected={item.id === pickedId}
            accentColor={colors.accent}
            borderColor={colors.border}
            onPress={() => setPickedId(item.id)}
          />
        )}
        style={styles.flex}
      />

      <Footer>
        <Button
          label={
            pickedModel.id === TINYASR_MODEL.id
              ? 'Use TinyASR (Recommended)'
              : installedSherpaIds.includes(pickedModel.id)
                ? `Use ${pickedModel.name}`
                : `Download ${formatBytes(pickedModel.totalBytes)} & continue`
          }
          onPress={confirm}
        />
      </Footer>
    </>
  );
}

function OnboardingModelCard({
  model,
  deviceRamGb,
  selected,
  accentColor,
  borderColor,
  onPress,
}: {
  model: AsrModelOption;
  deviceRamGb: number;
  selected: boolean;
  accentColor: string;
  borderColor: string;
  onPress: () => void;
}) {
  const styles = useStyles();
  const isTiny = model.backend === 'tinyasr';
  const ramTight = model.recommendedMinRamGb > deviceRamGb;
  return (
    <Pressable
      accessibilityRole="radio"
      accessibilityState={{ selected }}
      onPress={onPress}
      style={[styles.modelCard, selected && styles.modelCardSelected]}
    >
      <View style={styles.modelHeader}>
        <View style={styles.flex}>
          <Text style={styles.languageName}>{model.name}</Text>
          <Text style={styles.languageNative}>
            {model.provider} · {model.languageSummary}
          </Text>
        </View>
        <Icon
          name={selected ? 'checkmark-circle' : 'ellipse-outline'}
          size={24}
          color={selected ? accentColor : borderColor}
        />
      </View>
      <View style={styles.modelBadges}>
        <Text style={styles.modelBadge}>Speed: {model.speed}</Text>
        <Text style={styles.modelBadge}>Accuracy: {model.accuracy}</Text>
        <Text style={styles.modelBadge}>{isTiny ? '~35 MB/pack' : formatBytes(model.totalBytes)}</Text>
        <Text style={styles.modelBadge}>{model.mode}</Text>
        {model.builtInAutoDetect ? <Text style={styles.modelBadge}>Built-in auto-detect</Text> : null}
      </View>
      {ramTight ? (
        <Text style={styles.ramHint}>
          Needs ~{model.recommendedMinRamGb} GB RAM (this phone: ~{deviceRamGb} GB)
        </Text>
      ) : null}
    </Pressable>
  );
}

function Microphone({ onNext }: StepProps) {
  const styles = useStyles();
  const { setup, refresh } = useAppState();

  // Also covers permission granted from Android settings.
  const granted = setup?.micGranted ?? false;
  useEffect(() => {
    if (granted) onNext();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- only when the permission changes
  }, [granted]);

  return (
    <>
      <ScrollView contentContainerStyle={styles.step}>
        <Badge icon="mic-outline" />
        <Title text="Let it hear you" />
        <Body text="TinyDictate listens only while you dictate. Speech is turned into text on this phone and is never recorded or uploaded." />
        <DownloadStatus />
      </ScrollView>
      <Footer>
        <Button
          label="Allow microphone"
          onPress={async () => {
            await requestMicrophone();
            await refresh();
          }}
        />
        <Button variant="quiet" label="Not now" onPress={onNext} />
      </Footer>
    </>
  );
}

function EnableKeyboard({ onNext }: StepProps) {
  const { colors } = useTheme();
  const styles = useStyles();
  const { setup } = useAppState();

  const enabled = setup?.imeEnabled ?? false;
  useEffect(() => {
    if (enabled) onNext();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- only when the keyboard is turned on
  }, [enabled]);

  return (
    <>
      <ScrollView contentContainerStyle={styles.step}>
        <Badge icon="keyboard" />
        <Title text="Turn on the voice keyboard" />
        <Body text="In the next screen, find this row and switch it on:" />
        <View
          accessible
          accessibilityLabel="TinyDictate Voice, switched on"
          style={styles.sampleRow}
        >
          <Image source={require('../../assets/icon.png')} style={styles.sampleIcon} />
          <Text style={styles.sampleText}>TinyDictate Voice</Text>
          <View style={styles.sampleSwitch}>
            <View style={[styles.sampleThumb, { backgroundColor: colors.onAccent }]} />
          </View>
        </View>
        <Body text="Android shows the same warning for every keyboard you add. TinyDictate only uses the internet to download languages." />
        <DownloadStatus />
      </ScrollView>
      <Footer>
        <Button
          label="Open keyboard settings"
          onPress={() => getNativeModule().openInputMethodSettings()}
        />
        <Button variant="quiet" label="Not now" onPress={onNext} />
      </Footer>
    </>
  );
}

function TryIt({ onFinish }: StepProps) {
  const { colors } = useTheme();
  const styles = useStyles();
  const { setup, canDictate, downloads } = useAppState();
  const [text, setText] = useState('');
  const selected = setup?.imeSelected ?? false;
  const failed = downloads.length > 0 && downloads.every((d) => d.status === 'failed');

  if (!setup?.imeEnabled) {
    return (
      <>
        <ScrollView contentContainerStyle={styles.step}>
          <Badge icon="checkmark" />
          <Title text="You’re ready to dictate" />
          <Body text="Speak here in the app for now. You can turn on the voice keyboard anytime to dictate everywhere else." />
          <DownloadStatus />
        </ScrollView>
        <Footer>
          <Button
            busy={!canDictate && !failed}
            label={canDictate || failed ? 'Open TinyDictate' : 'Downloading…'}
            onPress={onFinish}
          />
        </Footer>
      </>
    );
  }

  return (
    <>
      <ScrollView contentContainerStyle={styles.step} keyboardShouldPersistTaps="handled">
        <Title text={text ? 'That’s all there is to it' : 'Give it a try'} />
        {text ? (
          <Body text="Do the same in any app: tap a text field, switch keyboard, speak." />
        ) : (
          <View style={styles.instructions}>
            <Instruction number={1} text="Tap the field below." />
            <Instruction
              number={2}
              done={selected}
              text="Switch to TinyDictate Voice with the keyboard or globe key at the bottom of the screen."
            />
            <Instruction number={3} text="Speak." />
          </View>
        )}
        <TextInput
          accessibilityLabel="Practice field"
          multiline
          onChangeText={setText}
          placeholder="Your words will appear here"
          placeholderTextColor={colors.textMuted}
          selectionColor={colors.accent}
          style={styles.practice}
          value={text}
        />
        <DownloadStatus />
      </ScrollView>
      <Footer>
        {text || selected ? (
          <Button busy={!canDictate && !failed} label="Done" onPress={onFinish} />
        ) : (
          <>
            <Button label="Switch keyboard" onPress={() => getNativeModule().showInputMethodPicker()} />
            <Button variant="quiet" label="Finish without trying" onPress={onFinish} />
          </>
        )}
      </Footer>
    </>
  );
}

function Instruction({ number, text, done = false }: { number: number; text: string; done?: boolean }) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <View style={styles.instruction}>
      <View style={styles.instructionNumber}>
        {done ? (
          <Icon name="checkmark" size={16} color={colors.accent} />
        ) : (
          <Text style={styles.instructionNumberText}>{number}</Text>
        )}
      </View>
      <Text style={styles.instructionText}>{text}</Text>
    </View>
  );
}

// Layout pieces

function Page({ header, children }: { header: ReactNode; children: ReactNode }) {
  const styles = useStyles();
  return (
    <SafeAreaView style={styles.page}>
      <KeyboardAvoidingView behavior="padding" style={styles.flex}>
        <View style={styles.header}>{header}</View>
        {children}
      </KeyboardAvoidingView>
    </SafeAreaView>
  );
}

function Dots({ count, current }: { count: number; current: number }) {
  const styles = useStyles();
  return (
    <View
      accessible
      accessibilityLabel={`Step ${current + 1} of ${count}`}
      style={styles.dots}
    >
      {Array.from({ length: count }, (_, i) => (
        <View key={i} style={[styles.dot, i === current && styles.dotCurrent]} />
      ))}
    </View>
  );
}

function Badge({ icon }: { icon: IconName }) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <View style={styles.badge}>
      <Icon name={icon} size={30} color={colors.accent} />
    </View>
  );
}

function Title({ text }: { text: string }) {
  const styles = useStyles();
  return (
    <Text accessibilityRole="header" style={styles.title}>
      {text}
    </Text>
  );
}

function Body({ text }: { text: string }) {
  return <Text style={useStyles().body}>{text}</Text>;
}

function Footer({ children }: { children: ReactNode }) {
  return <View style={useStyles().footer}>{children}</View>;
}

const useStyles = makeStyles((c) => ({
  flex: { flex: 1 },
  page: { flex: 1, backgroundColor: c.background },
  header: {
    height: 56,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 10,
  },
  dots: { flexDirection: 'row', gap: 6 },
  dot: { width: 6, height: 6, borderRadius: 3, backgroundColor: c.border },
  dotCurrent: { width: 22, backgroundColor: c.accent },
  footer: { paddingHorizontal: 24, paddingTop: 12, paddingBottom: 12, gap: 4 },
  title: { color: c.text, fontSize: 28, lineHeight: 35, fontWeight: '600' },
  body: { color: c.textMuted, fontSize: 16, lineHeight: 24 },
  welcome: { flexGrow: 1, justifyContent: 'center', padding: 28, gap: 28 },
  logo: { width: 84, height: 84, borderRadius: 22 },
  hero: { color: c.text, fontSize: 36, lineHeight: 43, fontWeight: '600', letterSpacing: -0.5 },
  promises: { gap: 18 },
  promise: { flexDirection: 'row', alignItems: 'center', gap: 14 },
  promiseText: { flex: 1, color: c.text, fontSize: 16, lineHeight: 23 },
  intro: { paddingHorizontal: 24, paddingBottom: 14, gap: 12 },
  languageList: { paddingHorizontal: 16, paddingBottom: 12, gap: 6 },
  language: {
    minHeight: 60,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    borderRadius: 16,
    paddingHorizontal: 16,
    paddingVertical: 8,
  },
  languageSelected: { backgroundColor: c.accentSoft },
  languageName: { color: c.text, fontSize: 16, fontWeight: '500' },
  languageNative: { color: c.textMuted, fontSize: 14 },
  filterRow: { gap: 8, paddingVertical: 2 },
  filterChip: {
    height: 34,
    paddingHorizontal: 14,
    borderRadius: 17,
    backgroundColor: c.sunken,
    alignItems: 'center',
    justifyContent: 'center',
  },
  filterChipActive: { backgroundColor: c.accent },
  filterChipText: { color: c.textMuted, fontSize: 13, fontWeight: '500' },
  filterChipTextActive: { color: c.onAccent },
  modelList: { paddingHorizontal: 16, paddingBottom: 12, gap: 10 },
  modelCard: {
    backgroundColor: c.surface,
    borderRadius: 16,
    padding: 14,
    gap: 8,
    borderWidth: 1,
    borderColor: 'transparent',
  },
  modelCardSelected: { backgroundColor: c.accentSoft, borderColor: c.accent },
  modelHeader: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  modelBadges: { flexDirection: 'row', flexWrap: 'wrap', gap: 6 },
  modelBadge: {
    color: c.textMuted,
    backgroundColor: c.sunken,
    paddingHorizontal: 8,
    paddingVertical: 3,
    borderRadius: 8,
    fontSize: 12,
    fontWeight: '500',
  },
  ramHint: { color: c.danger, fontSize: 12 },
  step: { flexGrow: 1, padding: 24, gap: 16 },
  badge: {
    width: 64,
    height: 64,
    borderRadius: 22,
    marginBottom: 8,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: c.accentSoft,
  },
  sampleRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 14,
    padding: 16,
    borderRadius: 18,
    backgroundColor: c.surface,
  },
  sampleIcon: { width: 36, height: 36, borderRadius: 18 },
  sampleText: { flex: 1, color: c.text, fontSize: 16, fontWeight: '500' },
  sampleSwitch: {
    width: 46,
    height: 28,
    borderRadius: 14,
    padding: 4,
    alignItems: 'flex-end',
    backgroundColor: c.accent,
  },
  sampleThumb: { width: 20, height: 20, borderRadius: 10 },
  instructions: { gap: 14 },
  instruction: { flexDirection: 'row', gap: 14 },
  instructionNumber: {
    width: 26,
    height: 26,
    borderRadius: 13,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: c.accentSoft,
  },
  instructionNumberText: { color: c.accent, fontSize: 14, fontWeight: '600' },
  instructionText: { flex: 1, color: c.text, fontSize: 16, lineHeight: 25 },
  practice: {
    minHeight: 120,
    borderRadius: 18,
    padding: 16,
    textAlignVertical: 'top',
    color: c.text,
    backgroundColor: c.surface,
    fontSize: 18,
    lineHeight: 26,
  },
}));
