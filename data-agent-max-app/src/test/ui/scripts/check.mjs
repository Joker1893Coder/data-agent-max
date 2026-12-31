import { readdirSync, readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const staticRoot = path.resolve(here, '../../../main/resources/static');
const files = [];
function walk(directory) {
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    const target = path.join(directory, entry.name);
    if (entry.isDirectory()) walk(target);
    else if (entry.name.endsWith('.js')) files.push(target);
  }
}
walk(staticRoot);
let failed = 0;
for (const file of files) {
  const result = spawnSync(process.execPath, ['--check', file], { stdio: 'inherit' });
  if (result.status !== 0) {
    failed += 1;
    console.error(`Syntax check failed: ${path.relative(staticRoot, file)}${result.error ? `\n${result.error.message}` : ''}`);
  }
}
for (const file of files) {
  const source = readFileSync(file, 'utf8');
  const unversioned = source.match(/from\s+['"]\.{1,2}\/[^'"]+\.js['"]/g) || [];
  if (unversioned.length) {
    failed += 1;
    console.error(`Unversioned browser imports: ${path.relative(staticRoot, file)} -> ${unversioned.join(', ')}`);
  }
  const stale = source.match(/from\s+['"]\.{1,2}\/[^'"]+\.js\?v=(?!5\.0\.0)[^'"]+['"]/g) || [];
  if (stale.length) {
    failed += 1;
    console.error(`Stale browser imports: ${path.relative(staticRoot, file)} -> ${stale.join(', ')}`);
  }
}
if (failed) process.exitCode = 1;
else console.log(`Syntax OK: ${files.length} JavaScript modules; all relative imports are versioned`);
