import { SplashScreen, Stack } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import * as SystemUI from 'expo-system-ui';
import { useEffect } from 'react';

import { AppStateProvider, useAppState } from '@/state/AppState';
import { FileJobsProvider } from '@/state/FileJobs';
import { ThemeProvider, useTheme } from '@/theme';

// A screen opened from a notification or the keyboard has the tabs behind it to go back to.
export const unstable_settings = { anchor: '(tabs)' };

SplashScreen.preventAutoHideAsync();

export default function RootLayout() {
  return (
    <AppStateProvider>
      <ThemedApp />
    </AppStateProvider>
  );
}

function ThemedApp() {
  const { settings } = useAppState();
  return (
    <ThemeProvider mode={settings.themeMode}>
      <Navigator />
    </ThemeProvider>
  );
}

function Navigator() {
  const { ready } = useAppState();
  const { colors, isDark } = useTheme();

  useEffect(() => {
    if (ready) SplashScreen.hideAsync();
  }, [ready]);

  useEffect(() => {
    // Shown behind the keyboard and during screen transitions.
    SystemUI.setBackgroundColorAsync(colors.background);
  }, [colors.background]);

  if (!ready) return null;

  return (
    <FileJobsProvider>
      <StatusBar style={isDark ? 'light' : 'dark'} />
      <Stack
        screenOptions={{
          contentStyle: { backgroundColor: colors.background },
          headerShadowVisible: false,
          headerStyle: { backgroundColor: colors.background },
          headerTintColor: colors.text,
          headerTitleStyle: { fontSize: 22, fontWeight: '600' },
        }}
      >
        <Stack.Screen name="(tabs)" options={{ headerShown: false }} />
        <Stack.Screen name="onboarding" options={{ headerShown: false, animation: 'fade' }} />
        <Stack.Screen name="add-languages" options={{ title: 'Add languages' }} />
        <Stack.Screen name="quality" options={{ title: '' }} />
        <Stack.Screen name="models" options={{ title: 'Speech models' }} />
        <Stack.Screen name="transcribing" options={{ title: '' }} />
        <Stack.Screen name="transcript" options={{ title: '' }} />
        <Stack.Screen name="settings" options={{ title: 'Settings' }} />
        <Stack.Screen name="my-words" options={{ title: 'My words' }} />
        <Stack.Screen name="floating-button" options={{ title: 'Floating button' }} />
        <Stack.Screen name="advanced" options={{ title: 'Advanced' }} />
        <Stack.Screen name="about" options={{ title: 'About and privacy' }} />
      </Stack>
    </FileJobsProvider>
  );
}
