UPDATE media_link
SET lifecycle_state = 'SCANNED',
    lifecycle_error = 'No matching title found. Choose a match to continue.'
WHERE lifecycle_state = 'FAILED'
  AND metadata_id IS NULL
  AND (lifecycle_error LIKE 'no provider match for %'
       OR lifecycle_error LIKE 'ParserFailure(reason=no provider match for %');
