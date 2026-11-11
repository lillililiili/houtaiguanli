CREATE FUNCTION reject_map_region_config_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Map region configuration versions are immutable';
END;
$$;
CREATE TRIGGER map_region_config_immutable
    BEFORE UPDATE OR DELETE ON map_region_config
    FOR EACH ROW EXECUTE FUNCTION reject_map_region_config_mutation();
