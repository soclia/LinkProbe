ALTER TABLE probe_rate_limit_settings
    DROP CONSTRAINT probe_rate_limit_settings_burst_capacity_check;
ALTER TABLE probe_rate_limit_settings
    ADD CONSTRAINT probe_rate_limit_settings_burst_capacity_check
    CHECK (burst_capacity BETWEEN 1 AND 100000);
