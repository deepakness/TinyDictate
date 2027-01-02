export const REPOSITORY = 'https://github.com/deepakness/TinyDictate';
const LATEST_RELEASE = 'https://api.github.com/repos/deepakness/TinyDictate/releases/latest';

/** Whether version `a`, such as "1.10.0", is newer than `b`. A leading "v" is fine. */
export function isNewerVersion(a: string, b: string): boolean {
  const parts = (version: string) => version.replace(/^v/, '').split('.').map((n) => parseInt(n, 10) || 0);
  const [x, y] = [parts(a), parts(b)];
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    const difference = (x[i] ?? 0) - (y[i] ?? 0);
    if (difference !== 0) return difference > 0;
  }
  return false;
}

/** The newest version on GitHub, such as "1.5.0". */
export async function fetchLatestVersion(): Promise<string> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 10_000);
  try {
    const response = await fetch(LATEST_RELEASE, { signal: controller.signal });
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    const { tag_name: tag } = (await response.json()) as { tag_name?: string };
    if (!tag) throw new Error('The release has no version');
    return tag.replace(/^v/, '');
  } finally {
    clearTimeout(timer);
  }
}
