/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.aurora.postgres;

class AuroraPostgres16TransformIntegrationTest extends AuroraPostgresTransformIntegrationSupport {
	@Override
	protected String image() {
		return "postgres:16.13";
	}
}
