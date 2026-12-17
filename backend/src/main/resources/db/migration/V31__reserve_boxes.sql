CREATE TABLE bh_slots (
 location_id BIGINT PRIMARY KEY,
 warehouse_id BIGINT NOT NULL,
 address VARCHAR(80) NOT NULL,
 category VARCHAR(16) NOT NULL,
 shelf_code VARCHAR(32) NOT NULL,
 level_no INT NOT NULL,
 slot_no INT NOT NULL,
 first_no INT NOT NULL,
 last_no INT NOT NULL,
 UNIQUE (warehouse_id,address),
 UNIQUE (warehouse_id,shelf_code,level_no,slot_no),
 INDEX (warehouse_id,category,first_no,last_no),
 FOREIGN KEY (warehouse_id,location_id) REFERENCES warehouse_locations(warehouse_id,id),
 CHECK (first_no BETWEEN 1 AND last_no AND last_no<=999999999)
);

CREATE TABLE bh_cards (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 warehouse_id BIGINT NOT NULL,
 location_id BIGINT NOT NULL,
 goods_id BIGINT NOT NULL,
 display_code VARCHAR(80) NOT NULL,
 override_reason VARCHAR(300) NULL,
 sequence_no INT NOT NULL,
 box_code VARCHAR(80) NOT NULL,
 claim_id BIGINT UNIQUE NOT NULL,
 state ENUM('RESERVED','ACTIVE','CANCELLED','RELEASED') NOT NULL,
 live_location BIGINT GENERATED ALWAYS AS (IF(state IN ('RESERVED','ACTIVE'),location_id,NULL)) STORED UNIQUE,
 issued_code VARCHAR(80) GENERATED ALWAYS AS (IF(state='CANCELLED',NULL,box_code)) STORED,
 created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP(6),
 active_at TIMESTAMP(6) NULL,
 closed_at TIMESTAMP(6) NULL,
 UNIQUE (warehouse_id,issued_code),
 INDEX (warehouse_id,display_code,sequence_no),
 FOREIGN KEY (location_id) REFERENCES bh_slots(location_id),
 FOREIGN KEY (goods_id) REFERENCES warehouse_goods(id),
 FOREIGN KEY (claim_id) REFERENCES warehouse_location_task_claims(id)
);
