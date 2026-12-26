--liquibase formatted sql

--changeset booking:001-extension
CREATE EXTENSION IF NOT EXISTS btree_gist;

--changeset booking:001-identity-tenant
CREATE TABLE app_user (
  id    uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  phone text NOT NULL UNIQUE,
  name  text
);
CREATE TABLE business (
  id       uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name     text NOT NULL,
  slug     text NOT NULL UNIQUE,
  timezone text NOT NULL
);
CREATE TABLE business_member (
  business_id uuid NOT NULL REFERENCES business,
  user_id     uuid NOT NULL REFERENCES app_user,
  role        text NOT NULL,
  PRIMARY KEY (business_id, user_id)
);
