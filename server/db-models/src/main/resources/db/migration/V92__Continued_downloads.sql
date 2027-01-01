-- When a person last continued automatic downloads, so that failures from before don't stop them again.
ALTER TABLE automation_state ADD COLUMN continued_at TEXT;
