/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.mysql;

class MySql80TransformIntegrationTest extends MySqlTransformIntegrationSupport {
	@Override
	protected String image() {
		return "mysql:8.0";
	}
}
