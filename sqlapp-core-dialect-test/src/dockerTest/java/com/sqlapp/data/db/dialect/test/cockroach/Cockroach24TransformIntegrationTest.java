/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.cockroach;

class Cockroach24TransformIntegrationTest extends CockroachTransformIntegrationTest {
	@Override
	protected String image() {
		return "cockroachdb/cockroach:v24.3.0";
	}
}
