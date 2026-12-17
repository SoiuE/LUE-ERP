CREATE TABLE putaway_plans (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  request_key VARCHAR(100) NOT NULL UNIQUE,
  warehouse_id BIGINT NOT NULL,
  goods_id BIGINT NOT NULL REFERENCES warehouse_goods(id),
  from_id BIGINT NOT NULL,
  created_by BIGINT NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (warehouse_id,from_id) REFERENCES warehouse_locations(warehouse_id,id),
  INDEX plan_source (warehouse_id,goods_id,from_id)
);
ALTER TABLE warehouse_location_task_claims
  ADD COLUMN planned_qty DECIMAL(18,4),
  ADD COLUMN stock_document_id BIGINT,
  ADD COLUMN closed_by BIGINT,
  ADD COLUMN closed_at TIMESTAMP NULL,
  ADD INDEX open_target (location_id,status,task_type);
