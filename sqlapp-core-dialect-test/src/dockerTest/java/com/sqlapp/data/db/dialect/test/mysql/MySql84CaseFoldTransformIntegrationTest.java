/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.mysql;

class MySql84CaseFoldTransformIntegrationTest extends MySqlTransformIntegrationSupport {
	@Override
	protected String image() {
		return "mysql:8.4";
	}

	@Override
	protected int lowerCaseTableNames() {
		return 1;
	}
}
