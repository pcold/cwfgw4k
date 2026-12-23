-- import_warnings is the last import's EspnImportWarnings; NULL means nothing imported since the last reset.
ALTER TABLE tournaments
    ADD COLUMN auto_finalize BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN import_warnings JSONB,
    ADD CONSTRAINT tournaments_import_warnings_object CHECK (jsonb_typeof(import_warnings) = 'object');
