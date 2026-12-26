--liquibase formatted sql
--changeset booking:007-general-tariff-days
ALTER TABLE tariff_rule DROP CONSTRAINT IF EXISTS tariff_rule_day_of_week_check;
ALTER TABLE tariff_rule
  ADD CONSTRAINT tariff_rule_day_of_week_range CHECK (day_of_week BETWEEN 0 AND 7);
