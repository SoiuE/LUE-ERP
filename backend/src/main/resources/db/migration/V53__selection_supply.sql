ALTER TABLE selection_specs ADD weight_kg DECIMAL(12,4) NULL;
CREATE TABLE selection_price_default (
 id TINYINT PRIMARY KEY,
 rule_id BIGINT NULL,
 updated_by BIGINT NULL,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 FOREIGN KEY(rule_id) REFERENCES pricing_rules(id),
 FOREIGN KEY(updated_by) REFERENCES users(id)
);
INSERT INTO selection_price_default(id) VALUES(1);
