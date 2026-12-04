import test from 'node:test';
import assert from 'node:assert/strict';
import { copyFile, mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { execFileSync } from 'node:child_process';
import { basename, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { tmpdir } from 'node:os';
import { JSDOM } from 'jsdom';

const root = fileURLToPath(new URL('..', import.meta.url));

test('SQL Trace identity is consistent across manifest, UI and build metadata', async () => {
  const manifest = await readFile(join(root, 'plugin.toml'), 'utf8');
  assert.equal(basename(root), 'sql-trace');
  assert.match(manifest, /^id = "aohan\.sql-trace"$/m);
  assert.match(manifest, /^name = "SQL Trace"$/m);
  assert.match(manifest, /icon = "icons\/sql-trace\.svg"/);
  assert.match(manifest, /icon-dark = "icons\/sql-trace-dark\.svg"/);
  assert.match(manifest, /id = "sql-trace"/);
  assert.doesNotMatch(manifest, /^executor\s*=/m);
  const agent = /\[\[contributes\.javaAgents\]\]\n([\s\S]*?)(?=\n\[|$)/.exec(manifest)[1];
  assert.match(agent, /^path = "agent\/sql-agent\.jar"$/m);
  const view = /\[\[contributes\.views\]\]\n([\s\S]*?)(?=\n\[|$)/.exec(manifest)[1];
  assert.match(view, /^icon = "icons\/sql-trace-view\.svg"$/m);
  assert.doesNotMatch(manifest, /sql-log|SQL Log/);
  const cargo = await readFile(join(root, 'Cargo.toml'), 'utf8');
  const cargoLock = await readFile(join(root, 'Cargo.lock'), 'utf8');
  assert.match(cargo, /name = "openidea-sql-trace"/);
  assert.doesNotMatch(cargoLock, /openidea-sql-log/);
  const pkg = JSON.parse(await readFile(join(root, 'package.json'), 'utf8'));
  const lock = JSON.parse(await readFile(join(root, 'package-lock.json'), 'utf8'));
  const version = /^version = "([^"]+)"$/m.exec(manifest)[1];
  assert.equal(/^version = "([^"]+)"$/m.exec(cargo)[1], version);
  assert.equal(pkg.version, version);
  assert.equal(lock.version, version);
  assert.equal(lock.packages[''].version, version);
  assert.equal(pkg.name, 'openidea-sql-trace-web');
  assert.equal(lock.name, pkg.name);
  assert.equal(lock.packages[''].name, pkg.name);
  const page = await readFile(join(root, 'web-src/index.html'), 'utf8');
  assert.match(page, /<title>SQL Trace<\/title>/);
  assert.match(page, /<strong>Trace<\/strong>/);
  assert.doesNotMatch(page, /SQL Log/);
});

test('the Agent and panel share the isolated SQL Trace protocol and registry', async () => {
  for (const file of ['src/lib.rs', 'scripts/observe-session.mjs',
    'sql-agent/src/main/java/io/openidea/sql/SessionServer.java']) {
    const text = await readFile(join(root, file), 'utf8');
    assert.ok(text.includes('openidea-sql-trace.v1'), file);
    assert.ok(text.includes('.openidea-sql-trace'), file);
    assert.ok(text.includes('/sql-trace'), file);
    assert.doesNotMatch(text, /openidea-sql-log|\/sql-log/, file);
  }
  const build = await readFile(join(root, 'scripts/build.sh'), 'utf8');
  assert.ok(build.includes('openidea_sql_trace.wasm'));
});

test('brand and view icons are small standalone sanitized SVG assets', async () => {
  for (const name of ['sql-trace.svg', 'sql-trace-dark.svg', 'sql-trace-view.svg']) {
    const source = await readFile(join(root, 'icons', name));
    assert.ok(source.length > 0 && source.length <= 16 * 1024);
    const dom = new JSDOM(source.toString(), { contentType: 'image/svg+xml' });
    try {
      const svg = dom.window.document.documentElement;
      assert.equal(svg.localName, 'svg');
      assert.equal(svg.getAttribute('viewBox'), '0 0 24 24');
      for (const element of dom.window.document.querySelectorAll('*')) {
        assert.ok(['svg', 'path'].includes(element.localName));
        for (const attribute of element.attributes) {
          assert.ok(!/^on/i.test(attribute.name));
          assert.ok(!['href', 'xlink:href', 'style'].includes(attribute.name));
          assert.ok(!/url\(/i.test(attribute.value));
        }
      }
    } finally { dom.window.close(); }
  }
});

test('icons use explicit filled paths and keep the same database-execution geometry', async () => {
  const geometries = [];
  for (const name of ['sql-trace.svg', 'sql-trace-dark.svg', 'sql-trace-view.svg']) {
    const source = await readFile(join(root, 'icons', name), 'utf8');
    assert.doesNotMatch(source, /\bstroke(?:-|=")/, `${name}: stroke rendering is inconsistent in the host`);
    // OpenIDEA 的 views 路径只取根元素内部内容，不能依赖根样式或 group 继承。
    const body = source.slice(source.indexOf('>') + 1, source.lastIndexOf('</svg>'));
    const dom = new JSDOM(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">${body}</svg>`,
      { contentType: 'image/svg+xml' });
    try {
      const paths = [...dom.window.document.querySelectorAll('path')];
      assert.equal(paths.length, 2);
      assert.ok(paths.every(path => path.getAttribute('fill')));
      assert.ok(paths.every(path => path.getAttribute('fill-rule') === 'evenodd'));
      geometries.push(paths.map(path => path.getAttribute('d')));
    } finally { dom.window.close(); }
  }
  assert.deepEqual(geometries[1], geometries[0]);
  assert.deepEqual(geometries[2], geometries[0]);
  assert.match(await readFile(join(root, 'icons/sql-trace.svg'), 'utf8'), /fill="#2878B8"/);
  assert.match(await readFile(join(root, 'icons/sql-trace-dark.svg'), 'utf8'), /fill="#63A5EF"/);
  assert.match(await readFile(join(root, 'icons/sql-trace-view.svg'), 'utf8'), /fill="currentColor"/);
});

test('package builder includes brand and view icons in the new plugin archive', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'sql-trace-package-test-'));
  try {
    for (const name of ['scripts', 'dist', 'agent', 'web', 'icons'])
      await mkdir(join(directory, name));
    await copyFile(join(root, 'scripts/package.py'), join(directory, 'scripts/package.py'));
    await writeFile(join(directory, 'plugin.toml'),
      'id = "aohan.sql-trace"\nversion = "0.1.0"\nicon = "icons/sql-trace.svg"\nicon-dark = "icons/sql-trace-dark.svg"\n');
    await writeFile(join(directory, 'dist/plugin.wasm'), Buffer.from([0, 97, 115, 109, 13, 0, 1, 0]));
    for (const name of ['agent/sql-agent.jar', 'README.md', 'LICENSE', 'NOTICE.md',
      'web/index.html', 'web/app.js', 'web/style.css'])
      await writeFile(join(directory, name), 'isolated package fixture');
    for (const name of ['icons/sql-trace.svg', 'icons/sql-trace-dark.svg', 'icons/sql-trace-view.svg'])
      await writeFile(join(directory, name), '<svg xmlns="http://www.w3.org/2000/svg"/>');
    execFileSync('python3', [join(directory, 'scripts/package.py')], { cwd: directory });
    const entries = JSON.parse(execFileSync('python3', ['-c',
      'import json,sys,zipfile; print(json.dumps(zipfile.ZipFile(sys.argv[1]).namelist()))',
      join(directory, 'dist/aohan.sql-trace-0.1.0.oiplugin')], { encoding: 'utf8' }));
    assert.equal(entries.length, 12);
    assert.ok(entries.includes('icons/sql-trace.svg'));
    assert.ok(entries.includes('icons/sql-trace-dark.svg'));
    assert.ok(entries.includes('icons/sql-trace-view.svg'));
  } finally { await rm(directory, { recursive: true, force: true }); }
});
