-- Another user logging in with an existing session only replaced its data.
UPDATE session
SET user_id = json_extract(data, '$.userId')
WHERE CASE WHEN json_valid(data) THEN json_extract(data, '$.userId') END <> user_id;

DELETE FROM session
WHERE user_id NOT IN (SELECT id FROM user);
