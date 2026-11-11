CREATE TABLE map_region_config (
    package_id VARCHAR(36) NOT NULL REFERENCES map_package(package_id),
    config_version INTEGER NOT NULL CHECK (config_version > 0),
    source VARCHAR(500) NOT NULL,
    source_url VARCHAR(1000) NOT NULL,
    data_version VARCHAR(100) NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    geojson_text TEXT NOT NULL,
    summary_json TEXT NOT NULL,
    created_by VARCHAR(36) NOT NULL,
    created_at BIGINT NOT NULL,
    PRIMARY KEY (package_id, config_version)
);
