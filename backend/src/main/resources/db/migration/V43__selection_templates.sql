ALTER TABLE selection_candidates ADD packing JSON;
CREATE TABLE selection_templates (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 category_id BIGINT NOT NULL,
 name VARCHAR(60) NOT NULL,
 payload JSON NOT NULL,
 created_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 archived_by BIGINT,
 active_name VARCHAR(60) GENERATED ALWAYS AS (IF(archived_by IS NULL,name,NULL)) STORED,
 UNIQUE KEY uq_category_template(category_id,active_name),
 FOREIGN KEY(category_id) REFERENCES goods_categories(id),
 FOREIGN KEY(created_by) REFERENCES users(id),
 FOREIGN KEY(archived_by) REFERENCES users(id)
);
INSERT INTO permissions(code,name,type) VALUES ('selection.templates.manage','管理选品规格模板','API');
INSERT INTO role_permissions(role_id,permission_id)
 SELECT r.id,p.id FROM roles r JOIN permissions p ON p.code='selection.templates.manage' WHERE r.code='ADMIN';
