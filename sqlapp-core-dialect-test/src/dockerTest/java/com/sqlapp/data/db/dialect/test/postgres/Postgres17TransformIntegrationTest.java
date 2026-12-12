/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.postgres;

class Postgres17TransformIntegrationTest extends PostgresTransformIntegrationSupport {
	@Override
	protected String image() {
		return "postgres:17.9";
	}
}
