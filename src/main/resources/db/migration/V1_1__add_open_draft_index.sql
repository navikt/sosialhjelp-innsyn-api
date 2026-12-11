CREATE UNIQUE INDEX idx_klage_metadata_digisos_id_vedtak_id_open
    ON klage_metadata (digisos_id, vedtak_filreferanse_id)
    WHERE status IN ('OPPRETTET', 'INNSENDING_FEILET');
