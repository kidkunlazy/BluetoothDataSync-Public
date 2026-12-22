import { createServer } from "node:http";
import { Readable } from "node:stream";
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import { ingest, insert, validKey } from "./worker.mjs";

const key = process.env.INGEST_KEY;
if (!validKey(key)) throw new Error("Set INGEST_KEY to 32–128 printable ASCII characters without spaces.");
const db = new DatabaseSync("advertisements.sqlite");
db.exec(readFileSync(new URL("schema.sql", import.meta.url), "utf8"));
const statement = db.prepare(insert);

createServer(async (req, res) => {
  try {
    const request = new Request("http://localhost" + req.url, {
      method: req.method,
      headers: req.headers,
      body: req.method === "POST" ? Readable.toWeb(req) : undefined,
      duplex: "half",
    });
    const response = await ingest(request, key, (mac, data) => statement.run(mac, data));
    res.writeHead(response.status, { "Content-Type": "application/json" });
    res.end(await response.text());
  } catch {
    res.writeHead(400).end();
  }
}).listen(8787, "127.0.0.1", () => console.log("Listening at http://127.0.0.1:8787/ingest"));
