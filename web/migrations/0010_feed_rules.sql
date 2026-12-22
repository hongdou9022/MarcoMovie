-- Legacy keyword lists continue to apply to VOD. Live sources start without filters.
ALTER TABLE feeds ADD COLUMN include_list TEXT NOT NULL DEFAULT '';
ALTER TABLE feeds ADD COLUMN live_allowlist TEXT NOT NULL DEFAULT '';
ALTER TABLE feeds ADD COLUMN live_denylist TEXT NOT NULL DEFAULT '';
ALTER TABLE feeds ADD COLUMN live_include_list TEXT NOT NULL DEFAULT '';
