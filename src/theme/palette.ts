/** Shared with the voice keyboard: keep in sync with `KeyboardTheme.kt`. */
export interface Palette {
  background: string;
  surface: string;
  sunken: string;
  border: string;
  text: string;
  textMuted: string;
  accent: string;
  onAccent: string;
  accentSoft: string;
  success: string;
  danger: string;
  dangerSoft: string;
  scrim: string;
  ripple: string;
}

export const lightPalette: Palette = {
  background: '#F7F8FA',
  surface: '#FFFFFF',
  sunken: '#ECEEF3',
  border: '#E1E4EB',
  text: '#14171F',
  textMuted: '#5B6270',
  accent: '#2F50D8',
  onAccent: '#FFFFFF',
  accentSoft: '#E6EBFF',
  success: '#1B7F4B',
  danger: '#C62F2F',
  dangerSoft: '#FCEBEA',
  scrim: 'rgba(13, 15, 21, 0.45)',
  ripple: 'rgba(20, 23, 31, 0.08)',
};

export const darkPalette: Palette = {
  background: '#0D0F15',
  surface: '#171A23',
  sunken: '#20242F',
  border: '#2A2F3B',
  text: '#F1F3F8',
  textMuted: '#9AA2B4',
  accent: '#9DB1FF',
  onAccent: '#0E1536',
  accentSoft: '#1E2747',
  success: '#6FD3A0',
  danger: '#FF9A93',
  dangerSoft: '#331A1C',
  scrim: 'rgba(0, 0, 0, 0.6)',
  ripple: 'rgba(241, 243, 248, 0.12)',
};
