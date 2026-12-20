ALTER TABLE selection_candidates
 ADD INDEX ix_selection_sources(goods_id,status),
 DROP INDEX goods_id,
 ADD source_only BOOLEAN NOT NULL DEFAULT FALSE;
