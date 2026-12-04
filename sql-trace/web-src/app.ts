import { formatSql } from './format';

type Bridge = { postMessage(text: string): void; onMessage(callback: (message: string) => void): void };
declare global { interface Window { openidea?: Bridge } }
type Session = { id: string; pid: string; directory: string; status: string };
type Row = { id: string; sessionId: string; startedAt: string; durationNanos: string; database: string; outcome: string; operation: string; preview: string; warning: boolean };
type Parameter = { index: number; setter: string; kind: string; value: unknown; truncated: boolean };
type Detail = { execution: { executionId: string; startedAt: string; database: string; durationNanos: string; outcome: string; sqlTemplate: string; parameters: Parameter[]; error: unknown; affectedRows: string | null }; rendered: { sql: string; status: string; warnings: string[] }; batch: { result: string | null; rendered: { sql: string; status: string } }[] | null; batchCount?: number };
const el = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const sessionSelect = el<HTMLSelectElement>('session');
const scroll = el<HTMLDivElement>('list-scroll');
const space = el<HTMLDivElement>('list-space');
const list = el<HTMLDivElement>('list-rows');
const search = el<HTMLInputElement>('search');
const database = el<HTMLSelectElement>('database');
const outcome = el<HTMLSelectElement>('outcome');
const dialog = el<HTMLDialogElement>('confirm-dialog');
const copyDialog = el<HTMLDialogElement>('copy-dialog');
let sessions: Session[] = [];
let retainedCount = 0;
let rows = new Map<number, Row>();
let pending = new Set<number>();
let total = 0;
let generation = 0;
let selected = '';
let detail: Detail | null = null;
let batchLoading = false;
let activeTab = 'sql';
let follow = true;
let updateTimer: ReturnType<typeof setTimeout> | undefined;
const rowHeight = 32;
const connectionFailure = '连接失败：应用会话可能已退出或未加载 Agent。请重新运行/调试后刷新会话；保留的历史 SQL 不代表应用仍在线。';
const clientId = Array.from(crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join('');

function post(message: Record<string, unknown>) {
  if (!window.openidea) { notice('请在 OpenIDEA 插件工具窗口中打开此面板。'); return; }
  window.openidea.postMessage(JSON.stringify({ ...message, clientId }));
}
function notice(text: string) {
  el('notice').textContent = text;
  el('notice').title = '';
  el('notice').hidden = !text;
}
function requestPage(offset: number) {
  if (pending.has(offset)) return;
  pending.add(offset);
  post({ op: 'request-page', offset, query: search.value, sessionId: sessionSelect.value, database: database.value, outcome: outcome.value, requestId: `${generation}:${offset}` });
}
function reloadRows() {
  generation++;
  rows.clear(); pending.clear();
  requestPage(0);
  renderRows();
}
function renderRows() {
  space.style.height = `${total * rowHeight}px`;
  const start = Math.max(0, Math.floor(scroll.scrollTop / rowHeight) - 3);
  const end = Math.min(total, start + Math.ceil(scroll.clientHeight / rowHeight) + 6);
  list.style.top = `${start * rowHeight}px`;
  list.replaceChildren();
  for (let i = start; i < end; i++) {
    const row = rows.get(i);
    const element = document.createElement('div');
    element.className = `record${row?.id === selected ? ' selected' : ''}`;
    element.setAttribute('role', 'row');
    element.setAttribute('aria-selected', String(row?.id === selected));
    if (!row) {
      element.textContent = '加载…';
      requestPage(Math.floor(i / 100) * 100);
    } else {
      const values = [
        new Date(row.startedAt).toLocaleTimeString('zh-CN', { hour12: false }),
        `${(Number(row.durationNanos) / 1e6).toFixed(1)}ms`,
        row.outcome === 'error' ? '失败' : '成功',
        row.preview.replace(/\s+/g, ' ')
      ];
      values.forEach((text, n) => {
        const span = document.createElement('span');
        span.className = ['time', 'duration', row.outcome, 'preview'][n];
        span.setAttribute('role', 'gridcell');
        span.textContent = text;
        element.append(span);
      });
      element.title = `${row.database} · ${row.operation}${row.warning ? ' · 存在采集警告' : ''}`;
      element.addEventListener('click', () => selectRow(row));
    }
    list.append(element);
  }
  el('empty').hidden = total > 0;
  scroll.setAttribute('aria-rowcount', String(total));
}
function selectRow(row: Row) {
  selected = row.id;
  detail = null;
  batchLoading = activeTab === 'batch';
  el('detail-meta').textContent = '正在加载所选记录…';
  el('sql-text').textContent = '';
  el('parameter-table').replaceChildren();
  el('batch-content').replaceChildren();
  el('completeness').hidden = true;
  el<HTMLButtonElement>('copy').disabled = true;
  post({ op: 'request-detail', id: selected, includeBatch: activeTab === 'batch' });
  renderRows();
}
function loadBatchIfNeeded() {
  if (activeTab !== 'batch' || !detail?.batchCount || detail.batch !== null || batchLoading) return;
  batchLoading = true;
  post({ op: 'request-detail', id: selected, includeBatch: true });
}
function showDetail() {
  el('parameter-table').hidden = activeTab !== 'parameters';
  el('batch-content').hidden = activeTab !== 'batch';
  el('sql-text').hidden = activeTab === 'parameters' || activeTab === 'batch';
  if (!detail) return;
  const e = detail.execution;
  el('detail-meta').textContent = `${e.database} · ${new Date(e.startedAt).toLocaleString('zh-CN')} · ${(Number(e.durationNanos) / 1e6).toFixed(3)}ms · ${e.outcome === 'success' ? '执行成功（不代表提交）' : '执行失败'}${e.affectedRows !== null ? ` · 影响 ${e.affectedRows} 行` : ''}`;
  const batchCount = detail.batchCount ?? detail.batch?.length ?? 0;
  if (batchCount) el('detail-meta').textContent += ` · SQL页显示首组，共${batchCount}组，其他在批处理页`;
  const full = detail.rendered.status === 'complete';
  el('completeness').hidden = false;
  el('completeness').className = full ? 'complete' : '';
  el('completeness').textContent = full ? '完整展示 · 不是数据库协议原文' : `部分/截断展示：${detail.rendered.warnings.join('；') || detail.rendered.status}`;
  if (activeTab !== 'parameters' && activeTab !== 'batch') {
    const content = activeTab === 'template' ? e.sqlTemplate : activeTab === 'error' ? (e.error ? JSON.stringify(e.error, null, 2) : '没有执行异常') : formatSql(detail.rendered.sql);
    el('sql-text').textContent = content;
  }
  const button = el<HTMLButtonElement>('copy');
  button.disabled = activeTab === 'batch' || activeTab === 'error';
  button.textContent = activeTab === 'template' ? '复制模板' : activeTab === 'parameters' ? '复制参数' : '复制展示 SQL';
  if (activeTab === 'parameters') {
    const table = document.createElement('table');
    const heading = document.createElement('tr');
    ['位置', '绑定方法', '类型', '值'].forEach(text => { const cell = document.createElement('th'); cell.textContent = text; heading.append(cell); });
    const head = document.createElement('thead'); head.append(heading); table.append(head);
    const body = document.createElement('tbody');
    e.parameters.forEach(p => {
      const row = document.createElement('tr');
      [String(p.index), p.setter, p.kind + (p.truncated ? '（截断）' : ''), p.value === null ? 'NULL' : typeof p.value === 'string' ? p.value : JSON.stringify(p.value)].forEach(text => {
        const cell = document.createElement('td'); cell.textContent = text; row.append(cell);
      });
      body.append(row);
    });
    table.append(body); el('parameter-table').replaceChildren(table);
  }
  if (activeTab === 'batch') {
    el('batch-content').replaceChildren();
    if (batchCount && detail.batch === null) { el('batch-content').textContent = '正在加载批处理…'; return; }
    if (!detail.batch?.length) { el('batch-content').textContent = '本记录没有可展示的批次；截断记录不能据此判断原执行是否为批处理。'; return; }
    detail.batch.forEach((item, index) => {
      const section = document.createElement('section'), heading = document.createElement('h3'), code = document.createElement('pre');
      const result = item.result === '-2' ? '成功，行数未知' : item.result === '-3' ? '该组失败' : item.result === null ? '未返回状态，不能推断是否执行' : `影响 ${item.result} 行`;
      heading.textContent = `参数组 ${index + 1} · ${result} · ${item.rendered.status}`;
      code.textContent = formatSql(item.rendered.sql);
      section.append(heading, code); el('batch-content').append(section);
    });
  }
}
function renderSessions() {
  const previous = sessionSelect.value;
  sessionSelect.replaceChildren();
  const all = document.createElement('option'); all.value = ''; all.textContent = '全部会话'; sessionSelect.append(all);
  sessions.forEach(s => {
    const option = document.createElement('option'); option.value = s.id;
    option.textContent = `PID ${s.pid} · ${s.status} · ${s.directory.split('/').pop()}`;
    sessionSelect.append(option);
  });
  if (sessions.some(s => s.id === previous)) sessionSelect.value = previous;
  else if (sessions.length === 1) sessionSelect.value = sessions[0].id;
  renderConnectionState();
  el<HTMLButtonElement>('connect').disabled = !sessionSelect.value || sessions.find(s => s.id === sessionSelect.value)?.status === 'connected';
  el<HTMLButtonElement>('disconnect').disabled = !sessionSelect.value || !['connected', 'connecting', 'subscribing'].includes(sessions.find(s => s.id === sessionSelect.value)?.status ?? '');
}
function renderConnectionState() {
  const connected = sessions.filter(s => s.status === 'connected').length;
  el('connection-state').textContent = sessions.length
    ? `${connected} 已连接 / ${sessions.length} 会话`
    : retainedCount
      ? `暂无运行会话 · ${retainedCount} 条历史记录；普通运行/调试后自动发现`
      : '未发现会话 · 普通运行/调试后自动发现';
  if (connected && el('notice').textContent === connectionFailure) notice('');
}
window.openidea?.onMessage(raw => {
  let message: Record<string, any>;
  try { message = JSON.parse(raw); } catch { notice('收到无法解析的面板消息'); return; }
  if (message.clientId !== clientId) return;
  switch (message.type) {
    case 'state':
      {
        const next = message.sessions as Session[];
        const changed = sessions.length !== next.length || sessions.some((session, index) =>
          session.id !== next[index].id || session.pid !== next[index].pid ||
          session.directory !== next[index].directory || session.status !== next[index].status);
        sessions = next;
        retainedCount = message.count;
        if (changed) renderSessions();
        else renderConnectionState();
      }
      el('counts').textContent = `${message.count} 条已保留记录`;
      el('loss').textContent = message.lost || message.evicted ? `Agent 丢失 ${message.lost} · 历史淘汰 ${message.evicted}` : '';
      if (message.count === 0 && (total > 0 || rows.size > 0 || selected !== '' || detail !== null)) {
        total = 0; selected = ''; detail = null; batchLoading = false; scroll.scrollTop = 0;
        el('sql-text').textContent = '';
        el('parameter-table').replaceChildren();
        el('batch-content').replaceChildren();
        el('completeness').hidden = true;
        el<HTMLButtonElement>('copy').disabled = true;
        el('detail-meta').textContent = '没有保留的执行记录';
        notice('当前缓存已清空或重建，旧执行记录不再可用；请重新采集。');
        reloadRows();
      }
      break;
    case 'page': {
      if (String(message.requestId).split(':')[0] !== String(generation)) return;
      pending.delete(message.offset);
      total = message.total;
      message.rows.forEach((row: Row, index: number) => rows.set(message.offset + index, row));
      space.style.height = `${total * rowHeight}px`;
      if (follow && !search.value && !outcome.value && !database.value) scroll.scrollTop = Math.max(0, total * rowHeight - scroll.clientHeight);
      renderRows();
      break;
    }
    case 'detail':
      if (message.execution?.executionId !== selected) break;
      if (message.batch === null && detail?.batch) message.batch = detail.batch;
      detail = message as unknown as Detail;
      if (detail.batch !== null || !detail.batchCount) batchLoading = false;
      loadBatchIfNeeded();
      showDetail(); break;
    case 'records-changed':
      if (!updateTimer) updateTimer = setTimeout(() => { updateTimer = undefined; reloadRows(); }, 250);
      break;
    case 'error':
      batchLoading = false;
      notice(String(message.message).startsWith('WebSocket connection failed:') ? connectionFailure : message.message);
      if (el('notice').textContent === connectionFailure) el('notice').title = message.message;
      break;
    case 'copied': notice('已复制。请注意 SQL 可能包含业务敏感值。'); break;
  }
});
el('refresh').addEventListener('click', () => post({ op: 'refresh-sessions' }));
el('connect').addEventListener('click', () => {
  const session = sessions.find(s => s.id === sessionSelect.value);
  if (!session) return;
  el('confirm-session').textContent = `PID ${session.pid} · ${session.directory}`;
  dialog.showModal();
});
el('confirm-connect').addEventListener('click', () => { dialog.close(); notice(''); post({ op: 'connect-session', sessionId: sessionSelect.value, confirmed: true }); });
el('cancel-connect').addEventListener('click', () => dialog.close());
el('disconnect').addEventListener('click', () => post({ op: 'disconnect-session', sessionId: sessionSelect.value }));
el('clear').addEventListener('click', () => {
  post({ op: 'clear-session', sessionId: sessionSelect.value });
  selected = ''; detail = null; batchLoading = false; el('sql-text').textContent = ''; el('completeness').hidden = true;
  el<HTMLButtonElement>('copy').disabled = true;
});
el('follow').addEventListener('click', () => {
  follow = !follow; el('follow').setAttribute('aria-pressed', String(follow));
  el('follow').textContent = follow ? '自动滚动' : '滚动已暂停'; renderRows();
});
el('copy').addEventListener('click', () => {
  if (!detail) return;
  if (activeTab === 'sql' && detail.rendered.status !== 'complete') { copyDialog.showModal(); return; }
  post({ op: 'copy', id: selected, content: activeTab === 'sql' ? 'sql' : activeTab });
});
el('cancel-copy').addEventListener('click', () => copyDialog.close());
el('confirm-copy').addEventListener('click', () => { copyDialog.close(); post({ op: 'copy', id: selected, content: 'sql' }); });
el('help').addEventListener('click', () => {
  el('help-panel').hidden = !el('help-panel').hidden;
  el('help').setAttribute('aria-expanded', String(!el('help-panel').hidden));
});
document.querySelectorAll<HTMLButtonElement>('[data-tab]').forEach(button => button.addEventListener('click', () => {
  activeTab = button.dataset.tab!;
  document.querySelectorAll('[data-tab]').forEach(tab => tab.classList.toggle('active', tab === button));
  loadBatchIfNeeded();
  showDetail();
}));
let searchTimer: ReturnType<typeof setTimeout>;
search.addEventListener('input', () => { clearTimeout(searchTimer); searchTimer = setTimeout(reloadRows, 200); });
[sessionSelect, database, outcome].forEach(select => select.addEventListener('change', () => { renderSessions(); scroll.scrollTop = 0; reloadRows(); }));
scroll.addEventListener('scroll', renderRows);
scroll.addEventListener('keydown', event => {
  if (!['ArrowUp', 'ArrowDown'].includes(event.key)) return;
  event.preventDefault();
  let index = [...rows].find(([_, row]) => row.id === selected)?.[0] ?? -1;
  index = Math.max(0, Math.min(total - 1, index + (event.key === 'ArrowDown' ? 1 : -1)));
  const row = rows.get(index);
  if (row) { selectRow(row); scroll.scrollTop = Math.max(0, index * rowHeight - scroll.clientHeight / 2); }
});
new ResizeObserver(renderRows).observe(scroll);
renderSessions();
post({ op: 'ready' }); requestPage(0);
setInterval(() => { if (!document.hidden && !sessions.length) post({ op: 'refresh-sessions' }); }, 2000);
