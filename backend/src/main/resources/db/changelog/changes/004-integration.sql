--liquibase formatted sql

--changeset booking:004-integration
CREATE TABLE webhook_endpoint (
  business_id uuid PRIMARY KEY REFERENCES business,
  url         text NOT NULL,
  secret      text NOT NULL
);
CREATE TABLE outbox_event (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  business_id     uuid NOT NULL REFERENCES business,
  type            text NOT NULL,
  payload         jsonb NOT NULL,
  status          text NOT NULL DEFAULT 'PENDING',
  attempts        int NOT NULL DEFAULT 0,
  next_attempt_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX outbox_pending_idx ON outbox_event (next_attempt_at) WHERE status = 'PENDING';
CREATE TABLE inbox_event (
  business_id uuid NOT NULL REFERENCES business,
  event_id    text NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (business_id, event_id)
);
