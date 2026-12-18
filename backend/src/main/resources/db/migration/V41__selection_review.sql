ALTER TABLE selection_candidates
 MODIFY status ENUM('DRAFT','READY','APPROVED') NOT NULL DEFAULT 'DRAFT',
 ADD goods_id BIGINT UNIQUE,
 ADD warehouse_id BIGINT,
 ADD FOREIGN KEY (goods_id) REFERENCES warehouse_goods(id),
 ADD FOREIGN KEY (warehouse_id) REFERENCES warehouses(id);

CREATE TABLE selection_reviews (
 candidate_id BIGINT NOT NULL,
 revision BIGINT NOT NULL,
 reviewer_id BIGINT NOT NULL,
 decision ENUM('APPROVE','RETURN') NOT NULL,
 reason VARCHAR(500) NOT NULL,
 reviewed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY(candidate_id,revision),
 FOREIGN KEY(candidate_id) REFERENCES selection_candidates(id),
 FOREIGN KEY(reviewer_id) REFERENCES users(id)
);
INSERT INTO permissions(code,name,type,path) VALUES
 ('selection.approve','选品审核及正式建档','API',NULL);
INSERT INTO role_permissions(role_id,permission_id)
 SELECT r.id,p.id FROM roles r JOIN permissions p ON p.code='selection.approve' WHERE r.code='ADMIN';
