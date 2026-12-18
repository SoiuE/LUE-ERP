CREATE TABLE goods_retirements (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 goods_id BIGINT NOT NULL,
 status ENUM('MOVING','CLEARED','CANCELLED') NOT NULL DEFAULT 'MOVING',
 live_goods BIGINT GENERATED ALWAYS AS (IF(status='CANCELLED',NULL,goods_id)) STORED UNIQUE,
 reason VARCHAR(500) NOT NULL,
 started_by BIGINT NOT NULL,
 started_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 reviewed_by BIGINT,
 reviewed_at DATETIME,
 review_note VARCHAR(500),
 FOREIGN KEY(goods_id) REFERENCES warehouse_goods(id)
);
INSERT INTO permissions(code,name,type) VALUES ('warehouse.retire.manage','货品淘汰与清空复核','API');
INSERT INTO role_permissions(role_id,permission_id)
 SELECT r.id,p.id FROM roles r JOIN permissions p ON p.code='warehouse.retire.manage' WHERE r.code='ADMIN';
