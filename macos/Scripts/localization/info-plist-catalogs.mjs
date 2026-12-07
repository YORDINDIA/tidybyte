import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { isDeepStrictEqual } from 'node:util';

// Audit the catalog that a clean package will compile. Check a local Xcode
// export as well when it exists and has been edited independently.
export function infoPlistCatalogs() {
  const renderer = fileURLToPath(new URL('./render-catalog.py', import.meta.url));
  const current = JSON.parse(execFileSync('python3', [renderer, 'InfoPlist', '-'], { encoding: 'utf8' }));
  const path = new URL('../../Configuration/InfoPlist.xcstrings', import.meta.url);
  if (existsSync(path)) {
    const exported = JSON.parse(readFileSync(path, 'utf8'));
    if (!isDeepStrictEqual(current, exported)) return [current, exported];
  }
  return [current];
}
