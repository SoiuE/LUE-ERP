CREATE TABLE goods_categories (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  code VARCHAR(16) NOT NULL UNIQUE,
  name VARCHAR(80) NOT NULL UNIQUE,
  next_number BIGINT NOT NULL DEFAULT 1,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO goods_categories(code,name) VALUES ('TZ','贴纸');

CREATE TABLE goods_code_issues (
  goods_id BIGINT PRIMARY KEY,
  category_id BIGINT NOT NULL,
  serial_no BIGINT NOT NULL,
  generation INT NOT NULL DEFAULT 1,
  display_code VARCHAR(100) NOT NULL,
  request_key VARCHAR(64) NOT NULL UNIQUE,
  issued_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_category_serial_generation(category_id,serial_no,generation),
  CONSTRAINT fk_issue_goods FOREIGN KEY(goods_id) REFERENCES warehouse_goods(id),
  CONSTRAINT fk_issue_category FOREIGN KEY(category_id) REFERENCES goods_categories(id)
);

CREATE TABLE platform_sku_registry (
  normalized VARCHAR(320) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin PRIMARY KEY,
  original_sku VARCHAR(160) NOT NULL,
  shop_id BIGINT NOT NULL,
  registered_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
-- Existing collisions keep their original mappings. All occupied keys remain unavailable.
INSERT INTO platform_sku_registry(normalized,original_sku,shop_id)
SELECT normalized,platform_sku,shop_id FROM (
  SELECT id,platform_sku,shop_id,
    UPPER(REGEXP_REPLACE(platform_sku,'[[:space:]]+','')) COLLATE utf8mb4_bin normalized,
    ROW_NUMBER() OVER (PARTITION BY UPPER(REGEXP_REPLACE(platform_sku,'[[:space:]]+','')) COLLATE utf8mb4_bin ORDER BY id) rn
  FROM shop_sku_mappings
) occupied WHERE rn=1;
