-- Retain device history and browser sessions. Existing member sessions are unaffected.
UPDATE sessions SET revoked=1 WHERE revoked=0 AND device_id IS NOT NULL AND user_id IN (SELECT id FROM users WHERE role='admin');
UPDATE devices SET revoked=1 WHERE revoked=0 AND user_id IN (SELECT id FROM users WHERE role='admin');
