DELETE FROM session
WHERE user_id NOT IN (SELECT id FROM user);
