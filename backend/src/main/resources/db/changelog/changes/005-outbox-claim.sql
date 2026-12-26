--liquibase formatted sql

--changeset booking:005-outbox-claim
ALTER TABLE outbox_event ADD COLUMN claimed_at timestamptz;
