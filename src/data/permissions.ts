import { getNativeModule } from '@native';
import { PermissionsAndroid } from 'react-native';

/** Asks for the microphone. After repeated refusals Android stops asking, so open its settings. */
export async function requestMicrophone(): Promise<boolean> {
  const result = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.RECORD_AUDIO);
  if (result === PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN) getNativeModule().openAppSettings();
  return result === PermissionsAndroid.RESULTS.GRANTED;
}
