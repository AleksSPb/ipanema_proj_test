--liquibase formatted sql

--changeset booking:008-outbox-claim-token
ALTER TABLE outbox_event ADD COLUMN claim_token uuid;
