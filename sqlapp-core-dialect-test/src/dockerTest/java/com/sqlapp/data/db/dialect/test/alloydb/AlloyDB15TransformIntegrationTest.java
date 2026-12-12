/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.alloydb;

class AlloyDB15TransformIntegrationTest extends AlloyDBTransformIntegrationSupport {
	@Override
	protected String image() {
		return "google/alloydbomni:15.17.0";
	}
}
