CREATE TABLE pricing_rules (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 name VARCHAR(60) NOT NULL,
 version_no INT NOT NULL,
 margin DECIMAL(7,4) NOT NULL,
 fee DECIMAL(7,4) NOT NULL,
 fixed_cost DECIMAL(14,4) NOT NULL,
 rounding ENUM('CENT','TENTH','NEAREST') NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uq_rule_version(name,version_no),
 FOREIGN KEY(created_by) REFERENCES users(id)
);
CREATE TABLE pricing_records (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 subject_type ENUM('SKU','XP') NOT NULL,
 subject_id BIGINT NOT NULL,
 suffix VARCHAR(32) NOT NULL,
 warehouse_id BIGINT,
 shop_id BIGINT,
 rule_id BIGINT NOT NULL,
 goods_cost DECIMAL(20,4) NOT NULL,
 packaging DECIMAL(20,4) NOT NULL,
 suggested DECIMAL(22,2) NOT NULL,
 declared DECIMAL(20,2),
 approved DECIMAL(20,2),
 profit DECIMAL(26,4) NOT NULL,
 margin_pct DECIMAL(30,4) NOT NULL,
 note VARCHAR(500) NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 INDEX ix_pricing_subject(subject_type,subject_id,id),
 FOREIGN KEY(rule_id) REFERENCES pricing_rules(id),
 FOREIGN KEY(warehouse_id) REFERENCES warehouses(id),
 FOREIGN KEY(shop_id) REFERENCES shops(id),
 FOREIGN KEY(created_by) REFERENCES users(id)
);
INSERT INTO permissions(code,name,type) VALUES
 ('pricing.quote','试算与保存定价记录','API'),('pricing.rules','维护定价规则版本','API');
INSERT INTO role_permissions(role_id,permission_id)
 SELECT r.id,p.id FROM roles r JOIN permissions p ON p.code IN ('pricing.quote','pricing.rules') WHERE r.code='ADMIN';
