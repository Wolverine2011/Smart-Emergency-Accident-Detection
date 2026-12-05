CREATE TABLE accounts (
  uid text PRIMARY KEY, name text NOT NULL, role text NOT NULL CHECK (role IN ('parent','normal')),
  phone text NOT NULL DEFAULT '', email text NOT NULL DEFAULT '', last_invite_at timestamptz
);
CREATE TABLE invites (
  digest text PRIMARY KEY, driver text NOT NULL REFERENCES accounts(uid), expires_at timestamptz NOT NULL
);
CREATE TABLE links (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), parent text NOT NULL REFERENCES accounts(uid),
  driver text NOT NULL REFERENCES accounts(uid), UNIQUE(parent, driver), CHECK (parent <> driver),
  status text NOT NULL CHECK (status IN ('pending','active','removal_requested','removed')),
  speed_limit integer NOT NULL DEFAULT 60 CHECK (speed_limit BETWEEN 30 AND 140)
);
CREATE INDEX links_driver ON links(driver);
CREATE TABLE telemetry (
  driver text PRIMARY KEY REFERENCES accounts(uid), captured_at bigint NOT NULL, payload jsonb NOT NULL
);
CREATE TABLE events (
  driver text NOT NULL REFERENCES accounts(uid), id uuid NOT NULL, captured_at bigint NOT NULL,
  payload jsonb NOT NULL, PRIMARY KEY(driver,id)
);
CREATE INDEX events_recent ON events(driver,captured_at DESC);
CREATE TABLE devices (token text PRIMARY KEY, owner_uid text NOT NULL REFERENCES accounts(uid));
