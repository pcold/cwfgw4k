-- Text returns a body exactly as stored; JSONB respaces it and reorders its members, so a hit differed from its miss.
-- TRUNCATE, not DELETE: it takes the ALTER's table lock up front, where a DELETE that upgrades to it can deadlock
-- with an upsert already waiting on a deleted row.
TRUNCATE cache;

ALTER TABLE cache ALTER COLUMN value TYPE TEXT;
