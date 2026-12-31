import { SplashScreen, Stack } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import * as SystemUI from 'expo-system-ui';
import { useEffect } from 'react';

import { AppStateProvider, useAppState } from '@/state/AppState';
import { ThemeProvider, useTheme } from '@/theme';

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
    <>
      <StatusBar style={isDark ? 'light' : 'dark'} />
      <Stack
        screenOptions={{
          contentStyle: { backgroundColor: colors.background },
          headerShadowVisible: false,
          headerStyle: { backgroundColor: colors.background },
          headerTintColor: colors.text,
          headerTitleStyle: { fontSize: 20, fontWeight: '600' },
        }}
      >
        <Stack.Screen name="index" options={{ headerShown: false }} />
        <Stack.Screen name="onboarding" options={{ headerShown: false, animation: 'fade' }} />
        <Stack.Screen name="languages" options={{ title: 'Languages' }} />
        <Stack.Screen name="models" options={{ title: 'Speech models' }} />
        <Stack.Screen name="transcribe" options={{ title: 'Transcribe audio' }} />
        <Stack.Screen name="settings" options={{ title: 'Settings' }} />
      </Stack>
    </>
  );
}
