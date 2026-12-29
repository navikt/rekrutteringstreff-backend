-- Rader bare for rom med eget navn. Rom uten rad vises som «Rom N».
CREATE TABLE romnavn
(
    romnavn_id            bigserial PRIMARY KEY,
    treffgjennomforing_id bigint NOT NULL REFERENCES treffgjennomforing (treffgjennomforing_id),
    romnummer             int    NOT NULL CHECK (romnummer >= 1),
    navn                  text   NOT NULL CHECK (char_length(navn) BETWEEN 1 AND 30),
    -- Deferrable gjør at begrensningen sjekkes per setning og ikke per rad, så flere romnumre kan senkes samtidig.
    CONSTRAINT romnavn_ett_per_rom UNIQUE (treffgjennomforing_id, romnummer) DEFERRABLE INITIALLY IMMEDIATE
);
