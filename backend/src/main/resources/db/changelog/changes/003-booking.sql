--liquibase formatted sql

--changeset booking:003-booking
CREATE TABLE booking (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  business_id     uuid NOT NULL,
  room_id         uuid NOT NULL,
  client_id       uuid NOT NULL REFERENCES app_user,
  starts_at       timestamptz NOT NULL,
  ends_at         timestamptz NOT NULL,
  status          text NOT NULL CHECK (status IN ('CONFIRMED','CANCELLED','COMPLETED')),
  total_price     numeric(12,2) NOT NULL,
  price_breakdown jsonb NOT NULL,
  idempotency_key text,
  version         int NOT NULL DEFAULT 0,
  FOREIGN KEY (business_id, room_id) REFERENCES room (business_id, id),
  CHECK (ends_at > starts_at),
  UNIQUE (business_id, idempotency_key),
  CONSTRAINT booking_no_overlap
    EXCLUDE USING gist (room_id WITH =, tstzrange(starts_at, ends_at) WITH &&)
    WHERE (status <> 'CANCELLED')
);
CREATE INDEX booking_calendar_idx ON booking (business_id, starts_at);
CREATE INDEX booking_client_idx ON booking (client_id, starts_at);
