import { Tabs } from 'expo-router';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Icon, type IconName } from '@/components/Icon';
import { useTheme } from '@/theme';

const TABS: { name: string; title: string; icon: IconName; selectedIcon: IconName }[] = [
  { name: 'index', title: 'Dictate', icon: 'mic-outline', selectedIcon: 'mic' },
  { name: 'files', title: 'Files', icon: 'document-text-outline', selectedIcon: 'document-text' },
  { name: 'languages', title: 'Languages', icon: 'globe-outline', selectedIcon: 'globe' },
];

export default function TabLayout() {
  const { colors } = useTheme();
  const insets = useSafeAreaInsets();
  return (
    <Tabs
      screenOptions={{
        headerShown: false,
        sceneStyle: { backgroundColor: colors.background },
        tabBarActiveTintColor: colors.accent,
        tabBarInactiveTintColor: colors.textMuted,
        tabBarLabelStyle: { fontSize: 13, fontWeight: '500' },
        tabBarStyle: {
          height: 68 + insets.bottom,
          paddingTop: 8,
          backgroundColor: colors.background,
          borderTopColor: colors.border,
          elevation: 0,
        },
      }}
    >
      {TABS.map(({ name, title, icon, selectedIcon }) => (
        <Tabs.Screen
          key={name}
          name={name}
          options={{
            title,
            tabBarIcon: ({ color, focused }) => (
              <Icon name={focused ? selectedIcon : icon} size={24} color={String(color)} />
            ),
          }}
        />
      ))}
    </Tabs>
  );
}
