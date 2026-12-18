CREATE TABLE selection_candidates (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 source_url VARCHAR(2048) NOT NULL,
 source_key VARCHAR(128) NOT NULL UNIQUE,
 title VARCHAR(300) NOT NULL DEFAULT '',
 english_title VARCHAR(500) NOT NULL DEFAULT '',
 category_id BIGINT,
 specification VARCHAR(300) NOT NULL DEFAULT '',
 purchase_price DECIMAL(16,4),
 notes VARCHAR(1000) NOT NULL DEFAULT '',
 status ENUM('DRAFT','READY') NOT NULL DEFAULT 'DRAFT',
 owner_id BIGINT NOT NULL,
 updated_by BIGINT NOT NULL,
 revision BIGINT NOT NULL DEFAULT 0,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 FOREIGN KEY (owner_id) REFERENCES users(id),
 FOREIGN KEY (category_id) REFERENCES goods_categories(id),
 INDEX selection_queue(status,id)
);
INSERT INTO permissions(code,name,type,path) VALUES
 ('selection.view','选品中心（含采购价）','MENU','/selection'),
 ('selection.edit','选品录入及提审','API',NULL);
INSERT INTO role_permissions(role_id,permission_id)
 SELECT r.id,p.id FROM roles r JOIN permissions p ON p.code IN ('selection.view','selection.edit') WHERE r.code='ADMIN';
