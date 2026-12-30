import type { ThemeMode } from '@native';
import { createContext, useContext, type ReactNode } from 'react';
import {
  StyleSheet,
  useColorScheme,
  type ImageStyle,
  type TextStyle,
  type ViewStyle,
} from 'react-native';

import { darkPalette, lightPalette, type Palette } from './palette';

export type { Palette } from './palette';

interface Theme {
  colors: Palette;
  isDark: boolean;
}

const ThemeContext = createContext<Theme>({ colors: lightPalette, isDark: false });

export function ThemeProvider({ mode, children }: { mode: ThemeMode; children: ReactNode }) {
  const system = useColorScheme();
  const isDark = mode === 'system' ? system === 'dark' : mode === 'dark';
  return (
    <ThemeContext value={isDark ? DARK : LIGHT}>{children}</ThemeContext>
  );
}

const LIGHT: Theme = { colors: lightPalette, isDark: false };
const DARK: Theme = { colors: darkPalette, isDark: true };

export const useTheme = () => useContext(ThemeContext);

type Style = ViewStyle & TextStyle & ImageStyle;

/** `const useStyles = makeStyles((c) => ({ ... }))`: one cached stylesheet per palette. */
export function makeStyles<T extends Record<string, Style>>(
  create: (colors: Palette) => T & Record<string, Style>
) {
  const cache = new Map<Palette, T>();
  return function useStyles(): T {
    const { colors } = useTheme();
    let styles = cache.get(colors);
    if (!styles) {
      styles = StyleSheet.create(create(colors)) as T;
      cache.set(colors, styles);
    }
    return styles;
  };
}
