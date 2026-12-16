package com.lue.erp.mapping;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class PlatformSkuRegistry {
    private PlatformSkuRegistry() {}

    public static void reserve(JdbcTemplate db, Object shop, Object raw) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("登记平台 SKU 需要事务");
        if (raw == null || raw.toString().isBlank() || raw.toString().length()>160)
            throw new IllegalArgumentException("平台 SKU 必填，最长 160 个字符");
        try {
            db.update("""
                INSERT INTO platform_sku_registry(normalized,original_sku,shop_id)
                VALUES(UPPER(REGEXP_REPLACE(CONVERT(? USING utf8mb4),'[[:space:]]+','')),?,?)
                """, raw, raw, shop);
        } catch (DuplicateKeyException conflict) {
            throw new IllegalArgumentException("平台 SKU 已被当前或历史映射占用（跨店铺，忽略空格和大小写），请核对原映射");
        }
    }
}
