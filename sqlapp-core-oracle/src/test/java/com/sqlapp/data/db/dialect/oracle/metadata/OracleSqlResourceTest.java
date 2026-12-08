/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.oracle.DialectHolder;
import com.sqlapp.data.db.metadata.SqlNodeCache;
import com.sqlapp.data.schemas.ProductVersionInfo;

class OracleSqlResourceTest {
	@Test
	void roleMemberReaderLoadsPackagedSql() {
		var reader = new OracleRoleMemberReader(DialectHolder.oracle26aiDialect);
		assertNotNull(reader.getSqlSqlNode(new ProductVersionInfo()));
	}

	@Test
	void allReferencedSqlResourcesLoadAndParse() throws Exception {
		Path sources = Path.of("src/main/java");
		Pattern sqlLiteral = Pattern.compile("\"([^\"]+\\.sql)\"");
		int references = 0;
		try (var paths = Files.walk(sources)) {
			for (Path source : paths.filter(path -> path.toString().endsWith(".java")).toList()) {
				var matcher = sqlLiteral.matcher(Files.readString(source));
				String className = sources.relativize(source).toString().replace('\\', '.').replace('/', '.')
						.replaceAll("\\.java$", "");
				while (matcher.find()) {
					String resource = matcher.group(1);
					Class<?> owner = Class.forName(className, false, getClass().getClassLoader());
					assertNotNull(owner.getResource(resource), className + ": " + resource);
					assertNotNull(SqlNodeCache.getInstance(owner).getString(resource), className + ": " + resource);
					references++;
				}
			}
		}
		assertTrue(references > 0, "No SQL resource references checked");
	}
}
