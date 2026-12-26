--liquibase formatted sql

--changeset booking:006-idempotency-fingerprint
ALTER TABLE booking ADD COLUMN idempotency_fingerprint text;
