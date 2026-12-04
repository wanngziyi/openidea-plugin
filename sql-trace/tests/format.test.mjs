import test from 'node:test';
import assert from 'node:assert/strict';
import { formatSql } from '../web-src/format.ts';

test('formatting keeps values and quoted identifiers intact', () => {
  const sql = "SELECT 'FROM WHERE SELECT' AS name, `where` FROM t WHERE id=1";
  const result = formatSql(sql);
  assert.ok(result.includes("'FROM WHERE SELECT'"));
  assert.ok(result.includes('`where`'));
  assert.ok(result.includes('\nFROM t\nWHERE id=1'));
});
test('dollar strings and comments are not reformatted', () => {
  const result = formatSql('SELECT $$FROM WHERE$$ /* SELECT FROM */ FROM t');
  assert.ok(result.includes('$$FROM WHERE$$'));
  assert.ok(result.includes('/* SELECT FROM */'));
});
test('Unicode dollar tags keep their body intact', () => {
  assert.ok(formatSql('SELECT $中文😀$FROM WHERE$中文😀$ FROM t').includes('$中文😀$FROM WHERE$中文😀$'));
});
