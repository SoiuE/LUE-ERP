ALTER TABLE shop_sku_mappings ADD review_version BIGINT NOT NULL DEFAULT 0;
CREATE TABLE retirement_shop_checks (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 retirement_id BIGINT NOT NULL,
 mapping_id BIGINT NOT NULL,
 mapping_version BIGINT NOT NULL,
 shop_id BIGINT NOT NULL,
 platform_sku VARCHAR(160) NOT NULL,
 sku_id BIGINT NOT NULL,
 confirmed BOOLEAN NOT NULL,
 note VARCHAR(500) NOT NULL,
 operator_id BIGINT NOT NULL,
 checked_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 INDEX retirement_mapping(retirement_id,mapping_id,id),
 FOREIGN KEY(retirement_id) REFERENCES goods_retirements(id),
 FOREIGN KEY(mapping_id) REFERENCES shop_sku_mappings(id)
);
