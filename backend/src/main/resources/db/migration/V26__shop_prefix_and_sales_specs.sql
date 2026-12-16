CREATE TABLE shop_sku_prefixes (
  shop_id BIGINT PRIMARY KEY,
  prefix VARCHAR(16) NOT NULL UNIQUE,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (shop_id) REFERENCES shops(id)
);

CREATE TABLE goods_sales_specs (
  sku_id BIGINT PRIMARY KEY,
  goods_id BIGINT NOT NULL,
  suffix VARCHAR(32) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,
  units DECIMAL(18,4) NOT NULL,
  UNIQUE KEY uk_goods_suffix(goods_id,suffix),
  FOREIGN KEY (goods_id) REFERENCES goods_code_issues(goods_id),
  FOREIGN KEY (sku_id) REFERENCES skus(id),
  CHECK (units>0)
);
