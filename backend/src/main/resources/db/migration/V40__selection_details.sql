CREATE TABLE selection_specs (
 candidate_id BIGINT NOT NULL,
 position_no INT NOT NULL,
 suffix VARCHAR(32) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,
 units DECIMAL(18,4) NOT NULL,
 PRIMARY KEY(candidate_id,suffix),
 FOREIGN KEY(candidate_id) REFERENCES selection_candidates(id),
 CHECK(units>0)
);
CREATE TABLE selection_shops (
 candidate_id BIGINT NOT NULL,
 shop_id BIGINT NOT NULL,
 PRIMARY KEY(candidate_id,shop_id),
 FOREIGN KEY(candidate_id) REFERENCES selection_candidates(id),
 FOREIGN KEY(shop_id) REFERENCES shops(id)
);
CREATE TABLE selection_images (
 candidate_id BIGINT NOT NULL,
 asset_id BIGINT NOT NULL,
 purpose ENUM('REFERENCE','FINAL') NOT NULL,
 position_no INT NOT NULL,
 PRIMARY KEY(candidate_id,purpose,asset_id),
 FOREIGN KEY(candidate_id) REFERENCES selection_candidates(id),
 FOREIGN KEY(asset_id) REFERENCES image_assets(id)
);
