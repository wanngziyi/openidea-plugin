export function formatSql(sql: string): string {
  let result = '';
  let i = 0;
  let depth = 0;
  while (i < sql.length) {
    const tail = sql.slice(i);
    const quote = sql[i];
    if ("'\"`".includes(quote)) {
      let end = i + 1;
      while (end < sql.length) {
        if (sql[end] === '\\') { end += 2; continue; }
        if (sql[end] === quote) {
          if (sql[end + 1] === quote) { end += 2; continue; }
          end++;
          break;
        }
        end++;
      }
      result += sql.slice(i, end);
      i = end;
      continue;
    }
    const delimiter = tail.match(/^\$(?:[A-Za-z_\u0080-\u{10FFFF}][A-Za-z_0-9\u0080-\u{10FFFF}]*)?\$/u)?.[0];
    if (delimiter) {
      const end = sql.indexOf(delimiter, i + delimiter.length);
      if (end >= 0) {
        result += sql.slice(i, end + delimiter.length);
        i = end + delimiter.length;
        continue;
      }
    }
    if (tail.startsWith('/*') || tail.startsWith('--') || tail.startsWith('#')) {
      const block = tail.startsWith('/*');
      const end = block ? sql.indexOf('*/', i + 2) : sql.indexOf('\n', i + 1);
      const stop = end < 0 ? sql.length : end + (block ? 2 : 1);
      result += sql.slice(i, stop);
      i = stop;
      continue;
    }
    const word = tail.match(/^[A-Za-z_][A-Za-z_0-9]*/)?.[0];
    if (word) {
      if (/^(SELECT|FROM|WHERE|JOIN|LEFT|RIGHT|INNER|GROUP|ORDER|HAVING|LIMIT|OFFSET|VALUES|SET|UNION|RETURNING)$/i.test(word)
        && result.trim() && !/\n\s*$/.test(result)) {
        result = result.trimEnd() + '\n' + '  '.repeat(Math.min(depth, 8));
      }
      result += word;
      i += word.length;
      continue;
    }
    if (quote === '(') depth++;
    if (quote === ')') depth = Math.max(0, depth - 1);
    result += quote;
    i++;
  }
  return result.trim();
}
