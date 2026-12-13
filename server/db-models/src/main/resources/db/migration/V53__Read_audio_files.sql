-- V34 and V47 looked for the name of the descriptor AUDIO, but its number is stored. So files of music and audiobook libraries
-- that older versions didn't support were never read again.
UPDATE media_link
SET lifecycle_state = 'NEW'
WHERE media_kind IN ('MUSIC', 'AUDIOBOOK')
  AND descriptor = 1
  AND metadata_id IS NULL;
