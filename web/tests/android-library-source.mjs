// Use the native module and pinned host-test dependency for each device independently.
import {createHash} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {join, resolve} from 'node:path';

export function androidLibrary(platform) {
  if (platform !== 'mobile' && platform !== 'tv') throw new Error('Unknown Android client');
  const pkg = platform === 'tv' ? 'com.cloud.movie.tv' : 'com.cloud.movie';
  const base = resolve(import.meta.dirname, '../../android-' + platform);
  const src = join(base, 'src/main/java', ...pkg.split('.'));
  const jar = join(base, 'tests/lib/json-20240303.jar');
  const hash = createHash('sha256').update(readFileSync(jar)).digest('hex');
  if (hash !== '3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed') {
    throw new Error('Unexpected org.json test dependency for ' + platform);
  }
  return {base, src, jar, pkg};
}
