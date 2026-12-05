CREATE TABLE pending_push (
  driver text NOT NULL, event_id uuid NOT NULL, parent text NOT NULL REFERENCES accounts(uid),
  token text NOT NULL, PRIMARY KEY(driver,event_id,token),
  FOREIGN KEY(driver,event_id) REFERENCES events(driver,id)
);
