import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import worker, { ingest, insert } from "./worker.mjs";

const key = "a".repeat(64);
const sample = { mac: "aa:bb:cc:dd:ee:ff", data: "020106FE" };
function request(body = JSON.stringify(sample), secret = key, type = "application/json; charset=utf-8") {
  return new Request("https://test.invalid/ingest", {
    method: "POST", headers: { "X-LC-Key": secret, "Content-Type": type }, body,
  });
}

test("accepts the Android POST and stores normalized values in SQLite", async () => {
  const db = new DatabaseSync(":memory:");
  db.exec(readFileSync(new URL("schema.sql", import.meta.url), "utf8"));
  const response = await ingest(request(), key, (mac, data) => db.prepare(insert).run(mac, data));
  assert.equal(response.status, 201);
  const row = db.prepare("SELECT * FROM advertisements").get();
  assert.equal(row.mac, "AA:BB:CC:DD:EE:FF");
  assert.equal(row.data, "020106fe");
  assert.ok(row.received_at);
  db.close();
});

test("Worker waits for a parameterized D1 write", async () => {
  let written;
  const DB = { prepare: sql => ({ bind: (...args) => ({ run: async () => { written = [sql, ...args]; } }) }) };
  assert.equal((await worker.fetch(request(), { DB, INGEST_KEY: key })).status, 201);
  assert.deepEqual(written, [insert, "AA:BB:CC:DD:EE:FF", "020106fe"]);
  assert.equal((await worker.fetch(request(), { INGEST_KEY: key })).status, 503);
});

test("rejects unknown routes, missing configuration and unauthorized writes", async () => {
  const routes = [
    [new Request("https://test.invalid/"), 404],
    [new Request("https://test.invalid/ingest"), 405],
    [request(undefined, ""), 401],
    [request(undefined, "b".repeat(64)), 401],
    [request("{}", key, "text/plain"), 415],
    [request("x".repeat(4097)), 413],
  ];
  assert.equal((await ingest(request(), undefined)).status, 503);
  for (const [req, expected] of routes) assert.equal((await ingest(req, key)).status, expected);
});

test("rejects malformed payloads before storage", async () => {
  for (const body of ["{", "null", "{}", ...[
    { mac: "ZZ:BB:CC:DD:EE:FF" }, { data: "" }, { data: "abc" }, { data: "xy" },
    { data: 1234 }, { data: "aa".repeat(1651) },
  ].map(fields => JSON.stringify({ ...sample, ...fields }))]) {
    assert.equal((await ingest(request(body), key)).status, 400);
  }
});

function fixture(t) {
  const db = new DatabaseSync(":memory:");
  t.after(() => db.close());
  db.exec(readFileSync(new URL("schema.sql", import.meta.url), "utf8"));
  const env = {
    INGEST_KEY: key, VIEW_KEY: "v".repeat(64),
    DB: {
      prepare(sql) {
        const statement = db.prepare(sql);
        const bind = (...args) => ({
          run: () => statement.run(...args),
          all: () => ({ results: statement.all(...args) }),
        });
        return { bind, ...bind() };
      },
      batch: queries => queries.map(query => query.all()),
    },
  };
  function read(params = "", token = env.VIEW_KEY) {
    return worker.fetch(new Request("https://test.invalid/api/records" + params, {
      headers: { Authorization: "Bearer " + token },
    }), env);
  }
  return { db, env, read };
}

test("dashboard serves a login shell and requires an independent read key", async t => {
  const { env, read } = fixture(t);
  const result = await worker.fetch(new Request("https://test.invalid/"), env);
  const html = await result.text();
  assert.match(html, /查看密钥/);
  assert.ok(!html.includes(env.VIEW_KEY) && !html.includes(key));
  const [, nonce, code] = html.match(/<script nonce="([^"]+)">([\s\S]+?)<\/script>/);
  assert.ok(result.headers.get("content-security-policy").includes("nonce-" + nonce));
  new Function(code); // Check syntax after embedding the script in HTML.
  assert.equal((await read("", "")).status, 401);
  assert.equal((await read("", key)).status, 401);
  assert.equal((await worker.fetch(request(undefined, env.VIEW_KEY), env)).status, 401);
  env.VIEW_KEY = key;
  assert.equal((await read()).status, 503);
  delete env.VIEW_KEY;
  assert.equal((await read()).status, 503);
});

test("read, export and scheduled cleanup use the same 72-hour boundary", async t => {
  const { db, env, read } = fixture(t);
  for (const age of ["-73 hours", "-72 hours", "-4319 minutes", "-23 hours"]) {
    db.prepare("INSERT INTO advertisements(received_at,mac,data) VALUES(datetime('now',?),?,?)")
      .run(age, sample.mac.toUpperCase(),sample.data);
  }
  const response = await read();
  assert.equal(response.headers.get("cache-control"), "no-store");
  const body = await response.json();
  assert.deepEqual(body.rows.map(r=>r.id), [4,3]);
  assert.equal(body.devices[0].total, 2);
  assert.equal(body.hours[0].total, 1);
  assert.equal((await (await read("?export=1")).json()).rows.length, 2);
  assert.equal(db.prepare("SELECT count(*) AS n FROM advertisements").get().n, 4);
  await worker.scheduled({}, env);
  await worker.scheduled({}, env);
  assert.deepEqual(db.prepare("SELECT id FROM advertisements ORDER BY id").all().map(r=>r.id), [3,4]);
});

test("device filter and cursor preserve page order across new writes", async t => {
  const { db, read } = fixture(t);
  const add = db.prepare(insert);
  for(let i=0;i<26;i++) add.run(sample.mac.toUpperCase(),sample.data);
  add.run("00:11:22:33:44:55","aa");
  const filter = "?mac=" + sample.mac;
  const first = await (await read(filter)).json();
  assert.equal(first.rows.length, 25);
  assert.equal(first.next, 2);
  assert.equal(first.devices.length, 2);
  assert.equal(first.hours[0].total, 26);
  add.run(sample.mac.toUpperCase(),sample.data);
  const last = await (await read(filter+"&before="+first.next)).json();
  assert.deepEqual(last.rows.map(r=>r.id), [1]);
  assert.equal(last.next, null);
  assert.equal((await read("?before=-1")).status, 400);
  assert.equal((await read("?mac=bad")).status, 400);
});
