/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.mariadb;

class Mariadb114TransformIntegrationTest extends MariadbTransformIntegrationSupport {
	@Override
	String image() {
		return "mariadb:11.4";
	}
}
