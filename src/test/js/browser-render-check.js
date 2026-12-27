/*
 * 无第三方依赖的浏览器渲染核验：通过 Chrome DevTools Protocol 打开预览页，
 * 等真实网络完成后截图，并列出页面实际请求过的 /api/tilesets 包内资源与瓦片。
 * 用法：先以 --remote-debugging-port=9222 启动 Chrome，再 node 本脚本 <url> <png路径>
 */
'use strict';
const fs = require('node:fs');

const url = process.argv[2];
const out = process.argv[3];
const action = process.argv[4];

async function main() {
    const tabs = await (await fetch('http://127.0.0.1:9222/json/list')).json();
    const page = tabs.find(t => t.type === 'page');
    if (!page) throw new Error('no page target');
    const ws = new WebSocket(page.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
        ws.onopen = resolve;
        ws.onerror = reject;
    });

    let id = 0;
    const pending = new Map();
    const logs = [];
    ws.onmessage = (event) => {
        const msg = JSON.parse(event.data);
        if (msg.method === 'Runtime.consoleAPICalled' && ['error', 'warning'].includes(msg.params.type)) {
            logs.push('[console.' + msg.params.type + '] ' + msg.params.args.map(a => a.value || a.description).join(' '));
        }
        if (msg.method === 'Log.entryAdded' && msg.params.entry.level !== 'verbose') {
            logs.push('[log.' + msg.params.entry.level + '] ' + msg.params.entry.text);
        }
        if (msg.id && pending.has(msg.id)) {
            const {resolve, reject} = pending.get(msg.id);
            pending.delete(msg.id);
            msg.error ? reject(new Error(JSON.stringify(msg.error))) : resolve(msg.result);
        }
    };
    const send = (method, params = {}) => new Promise((resolve, reject) => {
        const next = ++id;
        pending.set(next, {resolve, reject});
        ws.send(JSON.stringify({id: next, method, params}));
    });
    const evaluate = async (expression) => {
        const r = await send('Runtime.evaluate', {expression, returnByValue: true, awaitPromise: true});
        return r.result && r.result.value;
    };

    await send('Page.enable');
    await send('Runtime.enable');
    await send('Log.enable');
    await send('Page.navigate', {url});
    // 给真实 fetch / WebGL 渲染留时间，而不是虚拟时间
    await new Promise(r => setTimeout(r, 9000));
    if (action) {
        console.log('action:', action, '=>', await evaluate(action));
        await new Promise(r => setTimeout(r, 5000));
    }

    const info = await evaluate(`(() => ({
        title: document.title,
        cards: document.querySelectorAll('.chilo-style-card').length,
        activeStyle: (document.querySelector('.chilo-style-card.is-active, .chilo-style-card[aria-selected="true"]') || {}).textContent,
        resources: performance.getEntriesByType('resource').map(e => e.name).filter(n => n.includes('/fonts/') || n.includes('/sprites/') || n.includes('/style.json') || n.includes('.pbf')),
        canvas: !!document.querySelector('canvas.maplibregl-canvas'),
        hash: location.hash,
        activeCards: [...document.querySelectorAll('.chilo-style-card.is-active')].map(c => c.getAttribute('data-style-id')),
        coord: (document.querySelector('.maplibregl-ctrl-coord input') || {}).value,
        allResources: performance.getEntriesByType('resource').length,
        tileRequests: performance.getEntriesByType('resource').map(e => e.name).filter(n => n.includes('/api/tilesets/'))
    }))()`);
    console.log(JSON.stringify(info, null, 2));
    console.log('--- browser errors/warnings ---');
    logs.slice(0, 30).forEach(l => console.log(l.slice(0, 400)));

    const shot = await send('Page.captureScreenshot', {format: 'png', captureBeyondViewport: false});
    fs.writeFileSync(out, Buffer.from(shot.data, 'base64'));
    console.log('screenshot:', out, fs.statSync(out).size, 'bytes');
    ws.close();
}

main().catch(e => { console.error(e); process.exit(1); });
