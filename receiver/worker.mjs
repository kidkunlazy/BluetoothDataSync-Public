import { timingSafeEqual } from "node:crypto";

const privateHeaders = { "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" };
const reply = (status, message) => Response.json({ message }, { status, headers: privateHeaders });
const encoder = new TextEncoder();
const macPattern = /^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$/i;

export function validKey(value) {
  return typeof value === "string" && /^[!-~]{32,128}$/.test(value);
}

function matchesKey(supplied, key) {
  return validKey(supplied) && supplied.length === key.length &&
    timingSafeEqual(encoder.encode(supplied), encoder.encode(key));
}

export async function ingest(request, key, store) {
  if (new URL(request.url).pathname !== "/ingest") return reply(404, "Not found");
  if (request.method !== "POST") return reply(405, "POST required");
  if (!validKey(key)) return reply(503, "Receiver not configured");

  const supplied = request.headers.get("x-lc-key") ?? "";
  if (!matchesKey(supplied, key)) {
    return reply(401, "Unauthorized");
  }
  if (!/^application\/json(?:;|$)/i.test(request.headers.get("content-type") ?? "")) {
    return reply(415, "JSON required");
  }

  // Bound the actual bytes even for streamed requests without Content-Length.
  const reader = request.body?.getReader();
  if (!reader) return reply(400, "Missing body");
  const buffer = new Uint8Array(4096);
  let size = 0;
  let payload;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (size + value.length > buffer.length) {
        await reader.cancel();
        return reply(413, "Payload too large");
      }
      buffer.set(value, size);
      size += value.length;
    }
    payload = JSON.parse(new TextDecoder().decode(buffer.subarray(0, size)));
  } catch {
    return reply(400, "Invalid JSON");
  }

  const { mac, data } = payload ?? {};
  if (typeof mac !== "string" || !macPattern.test(mac) ||
      typeof data !== "string" || !/^(?:[0-9a-f]{2}){1,1650}$/i.test(data)) {
    return reply(400, "Expected MAC and hexadecimal data");
  }

  try {
    await store(mac.toUpperCase(), data.toLowerCase());
    return reply(201, "Stored");
  } catch {
    return reply(503, "Storage unavailable");
  }
}

export const insert = "INSERT INTO advertisements (mac, data) VALUES (?, ?)";

// SQLite CURRENT_TIMESTAMP and datetime('now') both use UTC at second precision.
const cutoff = "datetime('now', '-72 hours')";
const recent = "received_at > " + cutoff;
export const prune = "DELETE FROM advertisements WHERE received_at <= " + cutoff;

async function records(request, env, params) {
  if (request.method !== "GET") return reply(405, "GET required");
  if (!validKey(env.VIEW_KEY) || env.VIEW_KEY === env.INGEST_KEY) {
    return reply(503, "Viewer not configured");
  }
  const auth = request.headers.get("Authorization") ?? "";
  if (!auth.startsWith("Bearer ") || !matchesKey(auth.slice(7), env.VIEW_KEY)) {
    return reply(401, "Unauthorized");
  }

  const mac = (params.get("mac") || "").toUpperCase();
  const before = params.get("before");
  if ((mac && !macPattern.test(mac)) ||
      (before !== null && (!/^[1-9]\d*$/.test(before) || !Number.isSafeInteger(Number(before))))) {
    return reply(400, "Invalid filter");
  }
  const exporting = params.get("export") === "1";
  const limit = exporting ? 250 : 25;
  const where = recent + (mac ? " AND mac = ?" : "");
  const filters = mac ? [mac] : [];
  try {
    const statement = (sql, ...args) => {
      const query = env.DB.prepare(sql);
      return args.length ? query.bind(...args) : query;
    };
    const page = statement(
      "SELECT id, received_at, mac, data FROM advertisements WHERE " + where +
      (before ? " AND id < ?" : "") + " ORDER BY id DESC LIMIT ?",
      ...filters, ...(before ? [Number(before)] : []), limit + 1
    );
    const queries = [page];
    if (!exporting && !before) {
      queries.push(
        statement("SELECT mac, count(*) AS total, max(received_at) AS latest FROM advertisements WHERE " +
          recent + " GROUP BY mac ORDER BY latest DESC"),
        statement("SELECT (unixepoch() - unixepoch(received_at)) / 3600 AS age, count(*) AS total " +
          "FROM advertisements WHERE " + where + " AND received_at > datetime('now', '-24 hours') GROUP BY age",
          ...filters)
      );
    }
    const [rows, devices, hours] = await env.DB.batch(queries);
    return Response.json({
      rows: rows.results.slice(0, limit),
      next: rows.results.length > limit ? rows.results[limit - 1].id : null,
      devices: devices?.results, hours: hours?.results, now: Date.now(),
    }, { headers: privateHeaders });
  } catch {
    return reply(503, "Storage unavailable");
  }
}

export default {
  fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/" && request.method === "GET") return dashboard();
    if (url.pathname === "/api/records") return records(request, env, url.searchParams);
    return ingest(request, env.INGEST_KEY, (mac, data) =>
      env.DB.prepare(insert).bind(mac, data).run());
  },
  async scheduled(_event, env) {
    await env.DB.prepare(prune).run();
  },
};

// Keep the dashboard in the same file so it can also be pasted into the Workers editor.
function dashboard() {
  const nonce = crypto.randomUUID();
  const html = String.raw`<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>蓝牙广播记录</title>
<style>
*{box-sizing:border-box} [hidden]{display:none!important}
body{margin:0;background:#f4f7f9;color:#152e40;font:15px/1.55 system-ui,"Microsoft YaHei",sans-serif}
header{background:#102d3b;color:white}
main,nav{width:min(1100px,92%);margin:auto}
nav,.row{display:flex;align-items:center;gap:12px;flex-wrap:wrap}
nav{height:68px;font-size:18px;font-weight:650}
nav svg{width:34px;height:34px;background:#16b7a0;padding:5px;border-radius:10px}
button,input,select{font:inherit;padding:9px 15px;border:1px solid #cfdae1;border-radius:9px;background:white;color:inherit;max-width:100%}
button,select,summary{cursor:pointer}
button:hover{border-color:#008475}button:disabled{opacity:.45;cursor:default}
button.primary{background:#007b6e;color:white;border-color:#007b6e}
nav button{margin-left:auto;background:transparent;border-color:#54717f;font-size:14px;padding:5px 13px}
section,article,form{background:white;border:1px solid #dfe7ec;border-radius:16px;padding:22px;margin:18px 0}
form{width:min(410px,100%);margin:12vh auto 0;padding:32px;box-shadow:0 14px 40px #1935490a}
form input,form button{display:block;width:100%;margin-top:14px}
h1,h2,p{margin:0}h1{font-size:24px}h2{font-size:17px}
small,p,#page{color:#5c7283;font-size:14px}p{margin-top:8px}
#notice{text-align:center;color:#b23a2e;margin-top:12px}
#panel{margin:28px 0 48px}.push{margin-left:auto}
.grid{display:grid;grid-template-columns:repeat(3,1fr);gap:16px}
article{margin-bottom:0}strong{display:block;font-size:25px;margin-top:5px;font-variant-numeric:tabular-nums}
#bars{height:112px;display:flex;gap:1%;align-items:end;margin:18px 0 6px;background:repeating-linear-gradient(to top,#e8eef2 0 1px,transparent 1px 33.33%)}
#bars span{flex:1;background:#10a590;border-radius:4px 4px 0 0;min-height:2px}
#bars span:hover,#bars span:focus{background:#145366}
.labels{display:flex;justify-content:space-between;color:#627889;font-size:12px}
table{width:100%;border-collapse:collapse;table-layout:fixed;margin:15px 0}
th,td{text-align:left;padding:12px 8px;border-bottom:1px solid #e6edf1}
th{background:#f5f8fa;font-size:13px;color:#526979}
td{font:14px/1.6 Consolas,monospace;overflow-wrap:anywhere}
td:first-child,th:first-child{width:185px}td:nth-child(2),th:nth-child(2){width:180px}
summary{white-space:nowrap;overflow:hidden;text-overflow:ellipsis;color:#00776a}
details[open] summary{font-size:0}details[open] summary:after{content:"收起";font-size:14px}
@media(max-width:720px){
.grid{grid-template-columns:1fr 1fr;gap:10px;margin-top:15px}
article{margin:0}article:last-child{grid-column:1/-1}section,article{padding:15px}
#device{order:3;width:100%}strong{font-size:21px}
thead{display:none}table,tbody,tr,td{display:block}tr{padding:12px 0;border-bottom:1px solid #dfe7ec}
td,td:first-child,td:nth-child(2){width:100%;border:none;padding:2px 0}
td:first-child{color:#627889}td:nth-child(2){font-weight:bold}.row{gap:8px}
}
</style></head>
<body>
<header><nav><svg viewBox="0 0 24 24" fill="none" stroke="white" stroke-width="2" stroke-linejoin="round"><path d="M5 6l13 11-6 5V2l6 5L5 18"/></svg>蓝牙广播记录<button id="exit" hidden>退出</button></nav></header>
<main>
<form id="login"><h1>查看广播数据</h1><p>输入独立的查看密钥，浏览最近 72 小时的记录。</p>
<input aria-label="查看密钥" id="key" type="password" required autocomplete="off" placeholder="查看密钥">
<button class="primary">进入看板</button></form>
<div id="notice" role="status"></div>
<div id="panel" hidden>
<div class="row"><h1>接收概览</h1><select class="push" id="device" aria-label="筛选设备"></select><button class="primary" id="refresh">刷新</button></div>
<div class="grid">
<article><small>广播总数 · 72 小时</small><strong id="total"></strong></article>
<article><small>设备数 · 72 小时</small><strong id="count"></strong></article>
<article><small>最近接收 · 本地时间</small><strong id="latest"></strong></article>
</div>
<section><div class="row"><h2>每小时接收量</h2><small class="push" id="hour"></small></div>
<div id="bars"></div><div class="labels"><span>24 小时前</span><span>12 小时前</span><span>现在</span></div></section>
<section><div class="row"><h2>广播明细</h2><button class="push" id="csv">导出 CSV</button></div>
<p>按接收时间保留 72 小时。点击长数据可展开。</p>
<table><thead><tr><th>接收时间（本地）</th><th>MAC 地址</th><th>广播数据（HEX）</th></tr></thead><tbody id="rows"></tbody></table>
<div class="row"><small id="page"></small><button class="push" id="prev">上一页</button><button id="next">下一页</button></div>
</section></div></main>
<script nonce="${nonce}">
"use strict";
const el = id => document.getElementById(id);
let secret = "", cursors = [null], next = null, selected = "";
function logout(){
  secret = "";
  location.reload();
}
function localTime(utc){
  return new Date(utc.replace(" ","T")+"Z").toLocaleString("zh-CN",{hour12:false});
}
async function read(mac, before, exporting){
  const params = new URLSearchParams();
  if(mac) params.set("mac", mac);
  if(before) params.set("before", before);
  if(exporting) params.set("export","1");
  const response = await fetch("/api/records?"+params, {
    headers:{Authorization:"Bearer "+secret}, cache:"no-store", redirect:"error"
  });
  const result = await response.json();
  if(response.status === 401){
    if(el("login").hidden) logout();
    throw Error("查看密钥不正确，请重试。");
  }
  if(!response.ok) throw Error(result.message === "Viewer not configured"
    ? "请先在 Worker 中配置独立的 VIEW_KEY。" : "无法读取数据，请检查 D1 绑定和数据表。");
  return result;
}
function overview(data){
  const devices = data.devices.filter(d => !selected || d.mac === selected);
  el("device").replaceChildren(new Option("全部设备",""));
  for(const d of data.devices) el("device").add(new Option(d.mac,d.mac));
  if(selected && !devices.length) el("device").add(new Option(selected,selected));
  el("device").value = selected;
  el("total").textContent = devices.reduce((n,d)=>n+d.total,0).toLocaleString();
  el("count").textContent = devices.length;
  el("latest").textContent = devices.length ? localTime(devices[0].latest) : "暂无记录";
  const amounts = Array(24).fill(0);
  for(const h of data.hours) amounts[23-h.age] = h.total;
  const max = Math.max(1,...amounts);
  const label = "近 24 小时 · "+amounts.reduce((a,b)=>a+b,0)+" 条";
  el("hour").textContent = label;
  el("bars").replaceChildren();
  amounts.forEach((n,i)=>{
    const bar = document.createElement("span");
    bar.style.height = n/max*100+"%";
    bar.tabIndex = 0;
    const time = j => new Date(data.now-(24-j)*3600000).toLocaleTimeString("zh-CN",{hour:"2-digit",minute:"2-digit",hour12:false});
    bar.title = time(i)+" – "+time(i+1)+" · "+n+" 条";
    bar.setAttribute("aria-label",bar.title);
    bar.onmouseenter = bar.onfocus = bar.onclick = () => el("hour").textContent = bar.title;
    bar.onmouseleave = bar.onblur = () => el("hour").textContent = label;
    el("bars").append(bar);
  });
}
function render(rows){
  el("rows").replaceChildren();
  for(const row of rows){
    const tr = el("rows").insertRow();
    tr.insertCell().textContent = localTime(row.received_at);
    tr.insertCell().textContent = row.mac;
    const cell = tr.insertCell();
    if(row.data.length <= 32) cell.textContent = row.data;
    else {
      const details = document.createElement("details");
      const summary = document.createElement("summary");
      summary.textContent = row.data.slice(0,32)+"…";
      details.append(summary, row.data);
      cell.append(details);
    }
  }
  el("page").textContent = rows.length ? "第 "+cursors.length+" 页" : "暂无记录";
  el("csv").disabled = !rows.length;
}
async function run(action){
  el("notice").textContent = "";
  const controls = document.querySelectorAll("button:not(#exit),select");
  controls.forEach(button=>button.disabled=true);
  try { await action(); }
  catch(err){
    el("device").value = selected;
    if(!el("login").hidden) secret = "";
    el("notice").textContent = err.message;
  } finally {
    controls.forEach(button=>button.disabled=false);
    el("prev").disabled = cursors.length === 1;
    el("next").disabled = !next;
    el("csv").disabled = !el("rows").children.length;
  }
}
function load(mac, pages){
  return run(async()=>{
    const data = await read(mac,pages.at(-1));
    selected = mac;
    cursors = pages;
    next = data.next;
    if(data.devices) overview(data);
    render(data.rows);
    el("login").hidden = true;
    el("exit").hidden = el("panel").hidden = false;
  });
}
el("login").onsubmit = event=>{
  event.preventDefault();
  secret = el("key").value.trim();
  el("key").value = "";
  load("",[null]);
};
el("device").onchange = () => load(el("device").value,[null]);
el("refresh").onclick = () => load(selected,[null]);
el("next").onclick = () => load(selected,[...cursors,next]);
el("prev").onclick = () => load(selected,cursors.slice(0,-1));
el("exit").onclick = logout;
el("csv").onclick = () => run(async()=>{
  const parts = ["\uFEFFid,received_at_utc,mac,data_hex\r\n"];
  let cursor = null;
  do {
    const data = await read(selected,cursor,true);
    for(const r of data.rows) parts.push([r.id,r.received_at,r.mac,r.data].join(",")+"\r\n");
    cursor = data.next;
  } while(cursor);
  const link = document.createElement("a");
  link.href = URL.createObjectURL(new Blob(parts,{type:"text/csv;charset=utf-8"}));
  link.download = "ble-"+Date.now()+".csv";
  link.click();
  setTimeout(()=>URL.revokeObjectURL(link.href),1000);
});
</script></body></html>`;
  return new Response(html, { headers: {
    ...privateHeaders, "Content-Type": "text/html; charset=utf-8",
    "Referrer-Policy": "no-referrer",
    "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-" +
      nonce + "'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
  } });
}
