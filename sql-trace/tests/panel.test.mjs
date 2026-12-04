import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { JSDOM } from 'jsdom';

async function panel() {
  const html = await readFile(new URL('../web-src/index.html', import.meta.url), 'utf8');
  const script = await readFile(new URL('../web/app.js', import.meta.url), 'utf8');
  const dom = new JSDOM(html, { runScripts: 'outside-only', url: 'https://unit.example' });
  const sent = [];
  let receive;
  const window = dom.window;
  window.openidea = { postMessage: raw => sent.push(JSON.parse(raw)), onMessage: callback => receive = callback };
  window.ResizeObserver = class { observe() {} };
  window.HTMLDialogElement.prototype.showModal = function() { this.open = true; };
  window.HTMLDialogElement.prototype.close = function() { this.open = false; };
  Object.defineProperty(window.document.getElementById('list-scroll'), 'clientHeight', { value: 240 });
  window.eval(script);
  const clientId = sent[0].clientId;
  const message = value => receive(JSON.stringify({ ...value, clientId }));
  const rows = [
    { id: 'one', sessionId: 's', startedAt: '2026-12-03T10:00:00Z', durationNanos: '1000', database: 'mysql', outcome: 'success', operation: 'query', preview: 'SELECT 1' },
    { id: 'two', sessionId: 's', startedAt: '2026-12-03T10:00:01Z', durationNanos: '2000', database: 'mysql', outcome: 'success', operation: 'query', preview: 'SELECT 2' }
  ];
  const page = total => message({ type:'page', offset:0, total, rows, requestId:sent.findLast(x=>x.op==='request-page').requestId });
  const detail = (id, extra = {}) => message({type:'detail',execution:{executionId:id,startedAt:rows[0].startedAt,database:'mysql',durationNanos:'1000',outcome:'success',sqlTemplate:'SELECT ?',parameters:[{index:1,setter:'setString',kind:'string',value:'<img src=x onerror="window.injected=true">'}],error:null,affectedRows:null},rendered:{sql:"SELECT '<img src=x onerror=\"window.injected=true\">'",status:'complete',warnings:[]},batch:null,...extra});
  return {dom,window,sent,message,page,detail,receive,clientId,rows};
}

test('empty discovery explains ordinary Run and Debug without a dedicated executor', async () => {
  const p = await panel();
  try {
    p.message({ type:'state', sessions:[], count:0, lost:0, evicted:0 });
    const state = p.window.document.getElementById('connection-state').textContent;
    assert.match(state, /普通运行.*调试/);
    assert.doesNotMatch(state, /更多操作|使用 SQL Trace/);
    assert.equal(p.window.document.getElementById('connect').disabled, true);
    assert.equal(p.window.document.getElementById('notice').hidden, true);
    assert.equal(p.sent.some(message => message.op === 'connect-session'), false);
    const help = p.window.document.getElementById('help-panel').textContent;
    assert.match(help, /普通运行/);
    assert.match(help, /SQL_TRACE_AGENT_READY/);
    assert.doesNotMatch(help, /Run with SQL Trace|Debug with SQL Trace/);
  } finally { p.dom.window.close(); }
});

test('SQL history does not imply a live session and connection errors clear only on recovery', async () => {
  const p = await panel();
  try {
    p.page(2);
    p.window.document.querySelector('.record').click();
    p.detail('one');
    p.message({ type:'error', message:'WebSocket connection failed: Connection refused (os error 61)' });
    assert.match(p.window.document.getElementById('notice').textContent, /重新运行.*调试/);
    assert.match(p.window.document.getElementById('notice').title, /Connection refused/);
    p.message({ type:'state', sessions:[], count:2, lost:0, evicted:0 });
    assert.match(p.window.document.getElementById('connection-state').textContent, /历史/);
    assert.equal(p.window.document.querySelectorAll('.record').length, 2);
    assert.ok(p.window.document.getElementById('sql-text').textContent.includes('<img'));
    assert.equal(p.window.document.getElementById('connect').disabled, true);
    const sessions = [{ id:'new', pid:'2', directory:'/project', status:'available' }];
    p.message({ type:'state', sessions, count:2, lost:0, evicted:0 });
    assert.equal(p.window.document.getElementById('notice').hidden, false);
    p.message({ type:'state', sessions:[{ ...sessions[0], status:'connected' }], count:2, lost:0, evicted:0 });
    assert.equal(p.window.document.getElementById('notice').hidden, true);
    p.message({ type:'error', message:'capture gap warning' });
    p.message({ type:'state', sessions:[{ ...sessions[0], status:'connected' }], count:2, lost:0, evicted:0 });
    assert.equal(p.window.document.getElementById('notice').textContent, 'capture gap warning');
    assert.equal(p.window.document.getElementById('notice').hidden, false);
  } finally { p.dom.window.close(); }
});

test('captured SQL is text, not executable HTML', async () => {
  const p=await panel();
  try {
    p.page(2);
    p.window.document.querySelector('.record').click();
    p.detail('one');
    assert.ok(p.window.document.getElementById('sql-text').textContent.includes('<img'));
    assert.equal(p.window.document.querySelector('[onerror]'),null);
    assert.equal(p.window.injected,undefined);
  } finally {p.dom.window.close();}
});

test('foreign window replies are ignored and large lists stay virtualized', async () => {
  const p=await panel();
  try {
    p.receive(JSON.stringify({type:'state',clientId:'foreign',sessions:[{id:'secret'}],count:20}));
    assert.equal(p.window.document.getElementById('session').options.length,1);
    p.page(2000);
    assert.ok(p.window.document.querySelectorAll('.record').length<30);
  } finally {p.dom.window.close();}
});

test('selecting a new row must not copy or display a stale detail reply', async () => {
  const p=await panel();
  try {
    p.page(2);
    const rows=p.window.document.querySelectorAll('.record');
    rows[0].click();p.detail('one');
    rows[1].click();
    assert.equal(p.window.document.getElementById('copy').disabled,true);
    p.detail('one');
    assert.equal(p.window.document.getElementById('copy').disabled,true);
    p.detail('two');
    assert.equal(p.window.document.getElementById('copy').disabled,false);
  } finally {p.dom.window.close();}
});

test('an empty rebuilt cache removes stale rows, detail and late replies', async () => {
  const p=await panel();
  try {
    p.page(2);
    const oldRequest=p.sent.findLast(x=>x.op==='request-page').requestId;
    p.window.document.querySelector('.record').click();p.detail('one');
    p.message({type:'state',sessions:[],count:0,lost:0,evicted:0});
    assert.equal(p.window.document.querySelectorAll('.record').length,0);
    assert.equal(p.window.document.getElementById('copy').disabled,true);
    assert.equal(p.window.document.getElementById('sql-text').textContent,'');
    p.detail('one');
    p.message({type:'page',offset:0,total:2,rows:p.rows,requestId:oldRequest});
    assert.equal(p.window.document.querySelectorAll('.record').length,0);
    assert.equal(p.window.document.getElementById('copy').disabled,true);
  } finally {p.dom.window.close();}
});

test('count updates do not rebuild unchanged session options', async () => {
  const p=await panel();
  try {
    const sessions=[{id:'s',pid:'1',directory:'/project',status:'connected'}];
    p.message({type:'state',sessions,count:1,lost:0,evicted:0});
    const option=p.window.document.querySelector('#session option[value="s"]');
    p.message({type:'state',sessions,count:2,lost:0,evicted:0});
    assert.equal(p.window.document.querySelector('#session option[value="s"]'),option);
    assert.ok(p.window.document.getElementById('counts').textContent.includes('2'));
  } finally {p.dom.window.close();}
});

test('batch rendering is requested only when its tab is opened', async () => {
  const p=await panel();
  try {
    p.page(2);
    p.window.document.querySelector('.record').click();
    assert.equal(p.sent.findLast(x=>x.op==='request-detail').includeBatch,false);
    p.message({type:'detail',execution:{executionId:'one',startedAt:p.rows[0].startedAt,
      database:'mysql',durationNanos:'1000',outcome:'success',sqlTemplate:'SELECT 1',
      parameters:[],error:null,affectedRows:null},
      rendered:{sql:'SELECT 1',status:'complete',warnings:[]},batch:null,batchCount:2});
    p.window.document.querySelector('[data-tab="batch"]').click();
    assert.equal(p.sent.findLast(x=>x.op==='request-detail').includeBatch,true);
    assert.ok(p.window.document.getElementById('batch-content').textContent.includes('加载'));
    p.window.document.querySelector('[data-tab="batch"]').click();
    assert.equal(p.sent.filter(x=>x.op==='request-detail'&&x.includeBatch).length,1);
    p.window.document.querySelector('[data-tab="sql"]').click();
    assert.equal(p.window.document.getElementById('copy').disabled,false);
    p.detail('one',{batchCount:1,batch:[{result:'1',rendered:{sql:'SELECT 1',status:'complete'}}]});
    p.window.document.querySelector('[data-tab="batch"]').click();
    assert.equal(p.sent.filter(x=>x.op==='request-detail'&&x.includeBatch).length,1);
    assert.ok(p.window.document.getElementById('batch-content').textContent.includes('SELECT 1'));
  } finally {p.dom.window.close();}
});

test('opening the batch tab before the detail reply still loads its batches', async () => {
  const p=await panel();
  try {
    p.page(2);
    p.window.document.querySelector('.record').click();
    p.window.document.querySelector('[data-tab="batch"]').click();
    p.detail('one',{batchCount:1});
    assert.equal(p.sent.findLast(x=>x.op==='request-detail').includeBatch,true);
    assert.ok(p.window.document.getElementById('batch-content').textContent.includes('加载'));
  } finally {p.dom.window.close();}
});
