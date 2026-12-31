import { router } from 'expo-router';
import { useEffect, useState, type ReactNode } from 'react';
import {
  ActivityIndicator,
  Animated,
  Pressable,
  Switch,
  Text,
  TextInput,
  View,
  type StyleProp,
  type ViewStyle,
} from 'react-native';

import { Icon, type IconName } from '@/components/Icon';
import { makeStyles, useTheme } from '@/theme';

export function Button({
  label,
  onPress,
  variant = 'primary',
  icon,
  disabled = false,
  busy = false,
}: {
  label: string;
  onPress: () => void;
  variant?: 'primary' | 'soft' | 'quiet' | 'danger';
  icon?: IconName;
  disabled?: boolean;
  busy?: boolean;
}) {
  const { colors } = useTheme();
  const styles = useStyles();
  const color = {
    primary: colors.onAccent,
    soft: colors.text,
    quiet: colors.textMuted,
    danger: colors.danger,
  }[variant];
  return (
    <View
      style={[
        styles.buttonClip,
        variant === 'primary' && styles.buttonPrimary,
        variant === 'soft' && styles.buttonSoft,
        disabled && styles.disabled,
      ]}
    >
      <Pressable
        accessibilityRole="button"
        accessibilityState={{ disabled, busy }}
        android_ripple={{ color: colors.ripple }}
        disabled={disabled || busy}
        onPress={onPress}
        style={styles.button}
      >
        {busy ? <ActivityIndicator size="small" color={color} /> : null}
        {icon && !busy ? <Icon name={icon} size={20} color={color} /> : null}
        <Text
          style={[styles.buttonText, variant === 'primary' && styles.buttonTextStrong, { color }]}
        >
          {label}
        </Text>
      </Pressable>
    </View>
  );
}

export function IconButton({
  icon,
  label,
  onPress,
  color,
}: {
  icon: IconName;
  label: string;
  onPress: () => void;
  color?: string;
}) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      android_ripple={{ color: colors.ripple, borderless: true, radius: 22 }}
      onPress={onPress}
      style={styles.iconButton}
    >
      <Icon name={icon} size={22} color={color ?? colors.textMuted} />
    </Pressable>
  );
}

/** Title of a tab, with the way to Settings. */
export function TabHeader({ title }: { title: string }) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <View style={styles.tabHeader}>
      <Text accessibilityRole="header" numberOfLines={1} style={styles.tabTitle}>
        {title}
      </Text>
      <IconButton
        icon="settings-outline"
        label="Settings"
        color={colors.text}
        onPress={() => router.push('/settings')}
      />
    </View>
  );
}

export function Section({ title, children }: { title?: string; children: ReactNode }) {
  const styles = useStyles();
  return (
    <View style={styles.section}>
      {title ? (
        <Text accessibilityRole="header" style={styles.sectionTitle}>
          {title}
        </Text>
      ) : null}
      <View style={styles.card}>{children}</View>
    </View>
  );
}

export function Row({
  title,
  detail,
  detailColor,
  icon,
  leading,
  trailing,
  onPress,
  accessibilityLabel,
  selected,
}: {
  title: string;
  leading?: ReactNode;
  detail?: string;
  detailColor?: string;
  icon?: IconName;
  trailing?: ReactNode;
  onPress?: () => void;
  accessibilityLabel?: string;
  selected?: boolean;
}) {
  const { colors } = useTheme();
  const styles = useStyles();
  const content = (
    <>
      {leading}
      {icon ? <Icon name={icon} size={22} color={colors.textMuted} /> : null}
      <View style={styles.rowText}>
        <Text numberOfLines={2} style={styles.rowTitle}>
          {title}
        </Text>
        {detail ? (
          <Text style={[styles.rowDetail, detailColor ? { color: detailColor } : null]}>{detail}</Text>
        ) : null}
      </View>
      {trailing}
    </>
  );
  if (!onPress) return <View style={styles.row}>{content}</View>;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel}
      accessibilityState={selected === undefined ? undefined : { selected }}
      android_ripple={{ color: colors.ripple }}
      onPress={onPress}
      style={styles.row}
    >
      {content}
    </Pressable>
  );
}

export function SwitchRow({
  title,
  detail,
  value,
  onChange,
}: {
  title: string;
  detail?: string;
  value: boolean;
  onChange: (value: boolean) => void;
}) {
  const { colors, isDark } = useTheme();
  const styles = useStyles();
  return (
    <Pressable
      accessibilityRole="switch"
      accessibilityLabel={title}
      accessibilityHint={detail}
      accessibilityState={{ checked: value }}
      android_ripple={{ color: colors.ripple }}
      onPress={() => onChange(!value)}
      style={styles.row}
    >
      <View style={styles.rowText}>
        <Text style={styles.rowTitle}>{title}</Text>
        {detail ? <Text style={styles.rowDetail}>{detail}</Text> : null}
      </View>
      <Switch
        importantForAccessibility="no-hide-descendants"
        value={value}
        onValueChange={onChange}
        trackColor={{ false: colors.border, true: colors.accent }}
        thumbColor={value || !isDark ? '#FFFFFF' : colors.textMuted}
      />
    </Pressable>
  );
}

export function Chevron({ external = false }: { external?: boolean }) {
  const { colors } = useTheme();
  return (
    <Icon name={external ? 'open-outline' : 'chevron-forward'} size={18} color={colors.textMuted} />
  );
}

export function Segmented<T extends string | number>({
  label,
  options,
  value,
  onChange,
}: {
  label: string;
  options: { label: string; value: T }[];
  value: T;
  onChange: (value: T) => void;
}) {
  const styles = useStyles();
  return (
    <View style={styles.segmentedRow}>
      <Text style={styles.rowTitle}>{label}</Text>
      <View accessibilityRole="radiogroup" style={styles.segmented}>
        {options.map((option) => {
          const selected = option.value === value;
          return (
            <Pressable
              key={option.value}
              accessibilityRole="radio"
              accessibilityState={{ selected }}
              onPress={() => onChange(option.value)}
              style={[styles.segment, selected && styles.segmentSelected]}
            >
              <Text style={[styles.segmentText, selected && styles.segmentTextSelected]}>
                {option.label}
              </Text>
            </Pressable>
          );
        })}
      </View>
    </View>
  );
}

export function SearchField({
  value,
  onChange,
  placeholder,
}: {
  value: string;
  onChange: (value: string) => void;
  placeholder: string;
}) {
  const { colors } = useTheme();
  const styles = useStyles();
  return (
    <View style={styles.search}>
      <Icon name="search" size={18} color={colors.textMuted} />
      <TextInput
        accessibilityLabel={placeholder}
        autoCorrect={false}
        onChangeText={onChange}
        placeholder={placeholder}
        placeholderTextColor={colors.textMuted}
        returnKeyType="search"
        selectionColor={colors.accent}
        style={styles.searchInput}
        value={value}
      />
      {value ? <IconButton icon="close" label="Clear search" onPress={() => onChange('')} /> : null}
    </View>
  );
}

/** Thin bar that glides between values. */
export function ProgressBar({ value, style }: { value: number; style?: StyleProp<ViewStyle> }) {
  const styles = useStyles();
  const [animated] = useState(() => new Animated.Value(value));
  useEffect(() => {
    Animated.timing(animated, { toValue: value, duration: 250, useNativeDriver: false }).start();
  }, [animated, value]);
  return (
    <View
      accessibilityRole="progressbar"
      accessibilityValue={{ min: 0, max: 100, now: Math.round(value * 100) }}
      style={[styles.progressTrack, style]}
    >
      <Animated.View
        style={[
          styles.progressFill,
          { width: animated.interpolate({ inputRange: [0, 1], outputRange: ['0%', '100%'] }) },
        ]}
      />
    </View>
  );
}

const useStyles = makeStyles((c) => ({
  tabHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingLeft: 20,
    paddingRight: 10,
    paddingTop: 12,
    paddingBottom: 8,
  },
  tabTitle: { flexShrink: 1, color: c.text, fontSize: 28, lineHeight: 36, fontWeight: '600' },
  buttonClip: { borderRadius: 26, overflow: 'hidden' },
  buttonPrimary: { backgroundColor: c.accent },
  disabled: { opacity: 0.45 },
  button: {
    minHeight: 52,
    flexDirection: 'row',
    gap: 10,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 24,
  },
  buttonSoft: { backgroundColor: c.sunken },
  buttonText: { fontSize: 16, fontWeight: '500', textAlign: 'center' },
  buttonTextStrong: { fontWeight: '600' },
  iconButton: { width: 48, height: 48, alignItems: 'center', justifyContent: 'center' },
  section: { gap: 8 },
  sectionTitle: { color: c.textMuted, fontSize: 14, fontWeight: '500', marginLeft: 16 },
  card: {
    backgroundColor: c.surface,
    borderRadius: 18,
    overflow: 'hidden',
    paddingVertical: 4,
  },
  row: {
    minHeight: 56,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 14,
    paddingHorizontal: 16,
    paddingVertical: 10,
  },
  rowText: { flex: 1, gap: 2 },
  rowTitle: { color: c.text, fontSize: 16 },
  rowDetail: { color: c.textMuted, fontSize: 14, lineHeight: 19 },
  segmentedRow: { paddingHorizontal: 16, paddingVertical: 12, gap: 10 },
  segmented: { flexDirection: 'row', backgroundColor: c.sunken, borderRadius: 12, padding: 3 },
  segment: { flex: 1, minHeight: 38, alignItems: 'center', justifyContent: 'center', borderRadius: 10 },
  segmentSelected: { backgroundColor: c.surface },
  segmentText: { color: c.textMuted, fontSize: 14, fontWeight: '500' },
  segmentTextSelected: { color: c.text },
  search: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    height: 48,
    paddingLeft: 16,
    paddingRight: 4,
    borderRadius: 24,
    backgroundColor: c.sunken,
  },
  searchInput: { flex: 1, color: c.text, fontSize: 16, paddingVertical: 0 },
  progressTrack: { height: 6, borderRadius: 3, backgroundColor: c.border, overflow: 'hidden' },
  progressFill: { height: 6, borderRadius: 3, backgroundColor: c.accent },
}));
