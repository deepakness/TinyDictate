import Ionicons from '@expo/vector-icons/Ionicons';
import type { ComponentProps } from 'react';
import { Image } from 'react-native';

/** Ionicons has no keyboard, only a dial pad, so that one is an image. */
export type IconName = ComponentProps<typeof Ionicons>['name'] | 'keyboard';

/** Decorative icon. Screen readers skip it, so label the control around it. */
export function Icon({ name, size, color }: { name: IconName; size: number; color: string }) {
  if (name === 'keyboard') {
    return (
      <Image
        accessible={false}
        source={require('../../assets/keyboard.png')}
        style={{ width: size, height: size, tintColor: color }}
      />
    );
  }
  return (
    <Ionicons
      accessible={false}
      color={color}
      importantForAccessibility="no"
      name={name}
      size={size}
    />
  );
}
