import { build } from 'esbuild';
import { mkdir, copyFile } from 'node:fs/promises';
await mkdir('web', { recursive: true });
await build({ entryPoints: ['web-src/app.ts'], outfile: 'web/app.js', bundle: true, format: 'iife', target: 'es2022', minify: false });
await copyFile('web-src/index.html', 'web/index.html');
await copyFile('web-src/style.css', 'web/style.css');
