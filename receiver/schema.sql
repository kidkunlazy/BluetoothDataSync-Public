CREATE TABLE IF NOT EXISTS advertisements (
    id INTEGER PRIMARY KEY,
    received_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    mac TEXT NOT NULL,
    data TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS advertisements_received_at ON advertisements(received_at);
