import { getNativeModule } from '@native';
import { PermissionsAndroid, Platform } from 'react-native';

/** Asks for the microphone. After repeated refusals Android stops asking, so open its settings. */
export async function requestMicrophone(): Promise<boolean> {
  const result = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.RECORD_AUDIO);
  if (result === PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN) getNativeModule().openAppSettings();
  return result === PermissionsAndroid.RESULTS.GRANTED;
}

/**
 * Optional notification permission on Android 13+ so background audio file transcriptions show
 * live progress and a Cancel action in the notification shade.
 */
export async function requestNotifications(): Promise<boolean> {
  if (Platform.OS !== 'android' || Number(Platform.Version) < 33) return true;
  try {
    const result = await PermissionsAndroid.request(
      PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS
    );
    return result === PermissionsAndroid.RESULTS.GRANTED;
  } catch {
    return false;
  }
}
