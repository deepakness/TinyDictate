import {
  addTinyAsrListener,
  getNativeModule,
  isNativeModuleAvailable,
  type DictationDeltaEvent,
  type DictationErrorEvent,
  type DictationFinalizedEvent,
  type DictationSettings,
  type DictationStatusEvent,
} from '@native';
import { useCallback, useEffect, useRef, useState } from 'react';
import { AppState } from 'react-native';

export type DictationStatus = DictationStatusEvent['status'];

/** Dictation inside the app. Finished dictations are appended to one running note. */
export function useDictation(settings: DictationSettings) {
  const [status, setStatus] = useState<DictationStatus>('idle');
  const [note, setNote] = useState('');
  const [live, setLive] = useState({ confirmed: '', partial: '' });
  const [detected, setDetected] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const statusRef = useRef<DictationStatus>('idle');

  useEffect(() => {
    const subscriptions = [
      addTinyAsrListener<DictationStatusEvent>('onDictationStatus', (event) => {
        statusRef.current = event.status;
        setStatus(event.status);
        if (event.status === 'listening') {
          setDetected(event.detail && event.detail !== 'auto' ? event.detail : null);
        } else if (event.status === 'idle') {
          setLive({ confirmed: '', partial: '' });
        }
      }),
      addTinyAsrListener<DictationDeltaEvent>('onDictationDelta', (event) => {
        setLive((current) => ({
          confirmed: event.replacedAllCommittedText ?? current.confirmed + event.newlyCommittedText,
          partial: event.currentPartialText,
        }));
      }),
      addTinyAsrListener<DictationFinalizedEvent>('onDictationFinalized', (event) => {
        const text = event.fullText.trim();
        if (text) setNote((current) => (current ? `${current} ${text}` : text));
        setLive({ confirmed: '', partial: '' });
      }),
      addTinyAsrListener<DictationErrorEvent>('onDictationError', (event) => setError(event.message)),
      // Android silences the microphone in the background, so finish instead of recording nothing.
      AppState.addEventListener('change', (state) => {
        if (state === 'background' && statusRef.current !== 'idle') {
          getNativeModule().stopSandboxDictation();
        }
      }),
    ];
    return () => subscriptions.forEach((s) => s.remove());
  }, []);

  const start = useCallback(() => {
    if (!isNativeModuleAvailable) return;
    setError(null);
    setDetected(null);
    setLive({ confirmed: '', partial: '' });
    getNativeModule().startSandboxDictation(settings.activePackFile, settings.activeLanguage);
  }, [settings.activePackFile, settings.activeLanguage]);

  const stop = useCallback(() => {
    getNativeModule().stopSandboxDictation();
  }, []);

  const cancel = useCallback(() => {
    getNativeModule().cancelSandboxDictation();
    setLive({ confirmed: '', partial: '' });
  }, []);

  const clear = useCallback(() => {
    setNote('');
    setError(null);
  }, []);

  const confirmed = [note, live.confirmed].filter(Boolean).join(' ');
  return {
    status,
    isActive: status !== 'idle',
    confirmed,
    partial: live.partial,
    detected,
    error,
    start,
    stop,
    cancel,
    clear,
  };
}
