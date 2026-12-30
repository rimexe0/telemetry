-- The settings lock can also open by itself, a while after the owner asks
-- (owner request 2026-12-30). Such an unlock starts in the future and is
-- marked, because it does not make changes apply at once as the PIN does.
ALTER TABLE settings_unlocks ADD COLUMN IF NOT EXISTS waited BOOLEAN NOT NULL DEFAULT false;
