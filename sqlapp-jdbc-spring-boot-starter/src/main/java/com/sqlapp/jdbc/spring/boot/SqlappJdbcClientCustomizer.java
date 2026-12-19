/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.spring.boot;

import com.sqlapp.jdbc.client.SqlappJdbcClient;

/**
 * Changes the auto-configured client before it is built, for example to add
 * converters or programmatic mappings. Customizer beans are applied in order,
 * after the {@code sqlapp.jdbc} properties.
 */
@FunctionalInterface
public interface SqlappJdbcClientCustomizer {

	void customize(SqlappJdbcClient.Builder builder);
}
