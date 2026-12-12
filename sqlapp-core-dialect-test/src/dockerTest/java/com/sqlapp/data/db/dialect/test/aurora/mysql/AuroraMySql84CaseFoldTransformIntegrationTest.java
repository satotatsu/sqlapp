/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.aurora.mysql;

class AuroraMySql84CaseFoldTransformIntegrationTest extends AuroraMySqlTransformIntegrationSupport {
	@Override
	protected String image() {
		return "mysql:8.4";
	}

	@Override
	protected int lowerCaseTableNames() {
		return 1;
	}
}
