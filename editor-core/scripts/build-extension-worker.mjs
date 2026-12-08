import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rootDir = path.resolve(__dirname, '..');
const workerDir = path.join(rootDir, 'src/extensions/worker');
const outFile = path.join(rootDir, 'src/extensions/extension-worker.js');

const MODULE_ORDER = [
  'cancellation.js',
  'rpcProtocol.js',
  'extHostCommands.js',
  'extHostWindow.js',
  'extHostDocuments.js',
  'extHostEditor.js',
  'extHostWorkspace.js',
  'extHostProcess.js',
  'extHostDiagnostics.js',
  'extHostLanguageFeatures.js',
  'extHostLsp.js',
  'extHostLifecycle.js',
  'workerMain.js'
];

function stripModuleSyntax(source) {
  return source
    // Remove single-line and multi-line import statements
    .replace(/^\s*import\s+[\s\S]*?\s+from\s+['"][^'"]+['"];?\s*$/gm, '')
    .replace(/^\s*import\s+['"][^'"]+['"];?\s*$/gm, '')
    // Remove `export ` prefix on declarations
    .replace(/^\s*export\s+(?=(?:async\s+)?function\b|class\b|const\b|let\b|var\b)/gm, '')
    // Remove `export { ... };` re-export lines
    .replace(/^\s*export\s*\{[^}]*\};?\s*$/gm, '')
    .trim();
}

const chunks = MODULE_ORDER.map((fileName) => {
  const fullPath = path.join(workerDir, fileName);
  const raw = fs.readFileSync(fullPath, 'utf8');
  const body = stripModuleSyntax(raw);
  return `// --- ${fileName} ---\n${body}`;
});

const output = [
  '/**',
  ' * Crest-IDE Sandboxed Extension Host Worker',
  ' *',
  ' * GENERATED FILE — DO NOT EDIT DIRECTLY.',
  ' * Edit modules under src/extensions/worker/ and run: npm run build:worker',
  ' */',
  '(() => {',
  "  'use strict';",
  '',
  chunks.join('\n\n'),
  '})();',
  ''
].join('\n');

fs.writeFileSync(outFile, output, 'utf8');
console.log(`Built ${path.relative(rootDir, outFile)} from ${MODULE_ORDER.length} modules (${Buffer.byteLength(output)} bytes)`);
