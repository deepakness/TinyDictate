import type { FileTranscriptSegment } from '@native';

export function formatDuration(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds < 0) return '0:00';
  const total = Math.floor(seconds);
  const hrs = Math.floor(total / 3600);
  const mins = Math.floor((total % 3600) / 60);
  const secs = total % 60;
  const pad = (n: number) => String(n).padStart(2, '0');
  return hrs > 0 ? `${hrs}:${pad(mins)}:${pad(secs)}` : `${mins}:${pad(secs)}`;
}

export function formatEta(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds < 0) return 'Working out the time left…';
  if (seconds < 60) return 'Less than a minute left';
  return `About ${hoursAndMinutes(Math.ceil(seconds / 60))} left`;
}

/** How fast a file is being written down. Empty until there are words to count. */
export function formatSpeed(wordsPerSecond: number): string {
  if (!Number.isFinite(wordsPerSecond) || wordsPerSecond <= 0) return '';
  const words = Math.max(1, Math.round(wordsPerSecond));
  return `${words} ${words === 1 ? 'word' : 'words'} per second`;
}

/** How long a recording is, in words: "48 min". */
export function formatLength(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds <= 0) return '0 sec';
  if (seconds < 59.5) return `${Math.max(1, Math.round(seconds))} sec`;
  return hoursAndMinutes(Math.round(seconds / 60));
}

function hoursAndMinutes(minutes: number): string {
  if (minutes < 60) return `${minutes} min`;
  const rest = minutes % 60;
  return rest > 0 ? `${Math.floor(minutes / 60)} h ${rest} min` : `${minutes / 60} h`;
}

/** File name without its extension: "Interview.m4a" becomes "Interview". */
export function fileTitle(fileName: string): string {
  return fileName.replace(/\.[a-z0-9]{2,5}$/i, '') || fileName;
}

export function formatSrtTimestamp(seconds: number): string {
  const safe = Math.max(0, Number.isFinite(seconds) ? seconds : 0);
  const totalMs = Math.round(safe * 1000);
  const hrs = Math.floor(totalMs / 3_600_000);
  const mins = Math.floor((totalMs % 3_600_000) / 60_000);
  const secs = Math.floor((totalMs % 60_000) / 1000);
  const ms = totalMs % 1000;
  const pad2 = (n: number) => String(n).padStart(2, '0');
  const pad3 = (n: number) => String(n).padStart(3, '0');
  return `${pad2(hrs)}:${pad2(mins)}:${pad2(secs)},${pad3(ms)}`;
}

export function formatSegmentsAsSrt(segments: FileTranscriptSegment[]): string {
  return segments
    .filter((seg) => seg.text.trim().length > 0)
    .map((seg, idx) => {
      const start = formatSrtTimestamp(seg.start);
      const end = formatSrtTimestamp(Math.max(seg.end, seg.start + 0.2));
      return `${idx + 1}\n${start} --> ${end}\n${seg.text.trim()}`;
    })
    .join('\n\n');
}

export function joinSegmentsAsText(segments: FileTranscriptSegment[]): string {
  let out = '';
  for (const seg of segments) {
    const piece = seg.text.trim();
    if (!piece) continue;
    if (out && !out.endsWith('\n') && !piece.startsWith('\n')) {
      out += ' ';
    }
    out += piece;
  }
  return out;
}

export function formatSegmentsWithTimestamps(segments: FileTranscriptSegment[]): string {
  return segments
    .filter((seg) => seg.text.trim().length > 0)
    .map((seg) => `[${formatDuration(seg.start)}] ${seg.text.trim()}`)
    .join('\n');
}
