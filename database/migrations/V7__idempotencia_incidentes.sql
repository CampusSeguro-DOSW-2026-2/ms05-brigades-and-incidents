-- MS05 - BRIGADISTAS E INCIDENTES
-- Migracion V7: llave de idempotencia del incidente.
-- MS04 registra la solicitud de asistencia del check-in con esta llave. Cuando su cliente HTTP corta por timeout y el
-- reenvio periodico repite el envio, MS05 devuelve el incidente ya creado en vez de duplicarlo.

BEGIN;

ALTER TABLE incidente
    ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(100);

CREATE UNIQUE INDEX IF NOT EXISTS uq_incidente_idempotency
    ON incidente(idempotency_key)
    WHERE idempotency_key IS NOT NULL;

COMMIT;
