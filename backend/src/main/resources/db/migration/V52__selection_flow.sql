ALTER TABLE shop_sku_mappings MODIFY default_order_mode ENUM('JIT','WAREHOUSE') NULL DEFAULT NULL;
ALTER TABLE selection_candidates
 ADD price_snapshot JSON,
 ADD image_stage ENUM('PENDING','COLLECTED','PROCESSED'),
 ADD image_folder VARCHAR(500),
 ADD image_operator BIGINT,
 ADD image_updated_at DATETIME;
CREATE TABLE selection_listing_prices(
 candidate_id BIGINT NOT NULL, revision BIGINT NOT NULL,shop_id BIGINT NOT NULL,sku_id BIGINT NOT NULL,
 platform_sku VARCHAR(255) NOT NULL,price DECIMAL(18,2) NOT NULL,
 PRIMARY KEY(candidate_id,shop_id,sku_id), UNIQUE KEY listing_shop_sku(shop_id,sku_id),
 FOREIGN KEY(candidate_id) REFERENCES selection_candidates(id),FOREIGN KEY(shop_id) REFERENCES shops(id),FOREIGN KEY(sku_id) REFERENCES skus(id)
);
CREATE TABLE selection_draft_tasks(
 id BIGINT PRIMARY KEY AUTO_INCREMENT,candidate_id BIGINT NOT NULL,shop_id BIGINT NOT NULL,revision BIGINT NOT NULL,
 claim_key VARCHAR(100),claimed_by BIGINT,claimed_at DATETIME,
 draft_id VARCHAR(160),completed_by BIGINT,completed_at DATETIME,
 UNIQUE KEY one_shop_task(candidate_id,shop_id),UNIQUE KEY one_receipt(shop_id,draft_id),
 FOREIGN KEY(candidate_id) REFERENCES selection_candidates(id),FOREIGN KEY(shop_id) REFERENCES shops(id)
);
INSERT INTO permissions(code,name,type) VALUES ('selection.robot','影刀选品任务及状态回传','API');
INSERT INTO role_permissions(role_id,permission_id)
 SELECT r.id,p.id FROM roles r JOIN permissions p ON p.code='selection.robot' WHERE r.code='ADMIN';
