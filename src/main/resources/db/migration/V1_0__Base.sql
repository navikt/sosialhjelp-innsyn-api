CREATE TABLE klage_metadata
(
    klage_id uuid primary key,
    digisos_id uuid not null,
    vedtak_filreferanse_id uuid not null,
    kommunenummer varchar(10) not null,
    digital_klagefrist timestamp not null,
    opprettet timestamp not null,
    sendt timestamp,
    status varchar(50) not null
);

CREATE INDEX idx_klage_metadata_digisos_id_opprettet
    ON klage_metadata (digisos_id, opprettet);

CREATE INDEX idx_klage_metadata_vedtak_filreferanse_id_opprettet
    ON klage_metadata (vedtak_filreferanse_id, opprettet);


CREATE TABLE klage
(
    id uuid PRIMARY KEY,
    person_id varchar(50) not null,
    begrunnelse text,
    CONSTRAINT fk_klage_klage_metadata FOREIGN KEY (id) REFERENCES klage_metadata (klage_id) ON DELETE CASCADE
);