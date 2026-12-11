ALTER TABLE klage_metadata
    ALTER COLUMN opprettet TYPE timestamptz USING opprettet AT TIME ZONE 'Europe/Oslo';

ALTER TABLE klage ADD COLUMN sist_oppdatert timestamptz;

UPDATE klage k
SET sist_oppdatert = m.opprettet
FROM klage_metadata m
WHERE k.id = m.klage_id;

ALTER TABLE klage ALTER COLUMN sist_oppdatert SET NOT NULL;
