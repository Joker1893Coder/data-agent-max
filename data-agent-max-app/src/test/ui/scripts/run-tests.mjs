import { readdirSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const testDirectory = path.resolve(here, '../tests');
const files = readdirSync(testDirectory)
  .filter((name) => name.endsWith('.test.js'))
  .sort();

// Running node:test in-process also works in restricted Windows sandboxes
// where the default test runner cannot spawn child processes.
for (const file of files) {
  await import(pathToFileURL(path.join(testDirectory, file)).href);
}
