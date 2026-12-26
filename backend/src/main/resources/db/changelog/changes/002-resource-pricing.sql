--liquibase formatted sql

--changeset booking:002-room
CREATE TABLE room (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  business_id          uuid NOT NULL REFERENCES business,
  name                 text NOT NULL,
  slot_minutes         int NOT NULL DEFAULT 30 CHECK (slot_minutes > 0),
  min_duration_minutes int NOT NULL DEFAULT 60 CHECK (min_duration_minutes > 0),
  active               boolean NOT NULL DEFAULT true,
  UNIQUE (business_id, id)
);

--changeset booking:002-room-schedule
CREATE TABLE room_schedule (
  id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  business_id  uuid NOT NULL,
  room_id      uuid NOT NULL,
  day_of_week  smallint NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
  open_minute  int NOT NULL,
  close_minute int NOT NULL,
  FOREIGN KEY (business_id, room_id) REFERENCES room (business_id, id),
  CHECK (0 <= open_minute AND open_minute < close_minute AND close_minute <= 1440),
  EXCLUDE USING gist (room_id WITH =, day_of_week WITH =,
    int4range(open_minute, close_minute) WITH &&)
);

--changeset booking:002-tariff-rule
CREATE TABLE tariff_rule (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  business_id          uuid NOT NULL,
  room_id              uuid NOT NULL,
  day_of_week          smallint NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
  from_minute          int NOT NULL,
  to_minute            int NOT NULL,
  min_duration_minutes int NOT NULL DEFAULT 0,
  price_per_hour       numeric(12,2) NOT NULL CHECK (price_per_hour >= 0),
  FOREIGN KEY (business_id, room_id) REFERENCES room (business_id, id),
  CHECK (0 <= from_minute AND from_minute < to_minute AND to_minute <= 1440),
  EXCLUDE USING gist (room_id WITH =, day_of_week WITH =,
    min_duration_minutes WITH =, int4range(from_minute, to_minute) WITH &&)
);
