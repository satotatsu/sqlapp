/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.command.migration.model;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import javax.tools.ToolProvider;

/**
 * Compiles a step work class into its own directory, outside the test class
 * path, as a project's build would for {@code stepClasspath}.
 */
final class StepClassCompiler {
	private StepClassCompiler() {
	}

	/**
	 * Source of a work that explodes each input row into an order and two lines.
	 */
	static String explode(String packageName, String className, String initializedProperty) {
		return """
				package %s;

				import com.sqlapp.data.schemas.migration.MigrationTreeStep;
				import com.sqlapp.jdbc.sql.JdbcTreeDataSession;

				public class %s implements MigrationTreeStep.Work {
				    static {
				        System.setProperty("%s", "true");
				    }

				    @Override
				    public void run(JdbcTreeDataSession session, MigrationTreeStep.Context context)
				            throws java.sql.SQLException {
				        int factor = ((Number) context.parameters().getOrDefault("factor", 1)).intValue();
				        var orders = context.table("orders");
				        var lines = context.table("order_lines");
				        try (var statement = context.connection().createStatement();
				                var rows = statement.executeQuery(
				                        "SELECT id, value FROM " + context.relation("input") + " ORDER BY id")) {
				            while (rows.next()) {
				                int id = rows.getInt(1);
				                int value = rows.getInt(2) * factor;
				                var order = session.newRow(orders);
				                order.put("id", id);
				                order.put("total", value * 2);
				                order.insert();
				                for (int line = 1; line <= 2; line++) {
				                    var child = session.newRow(lines);
				                    child.put("order_id", id);
				                    child.put("line", line);
				                    child.put("amount", value);
				                    child.insert();
				                }
				            }
				        }
				    }
				}
				""".formatted(packageName, className, initializedProperty);
	}

	/** Compiles one class; returns the output directory. */
	static Path compile(Path directory, String packageName, String className, String source) throws IOException {
		Path sources = Files.createDirectories(directory.resolve("src"));
		Path file = sources.resolve(className + ".java");
		Files.writeString(file, source);
		Path classes = Files.createDirectories(directory.resolve("classes"));
		int status = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-classpath",
				System.getProperty("java.class.path"), "-d", classes.toString(), file.toString());
		if (status != 0) {
			throw new IllegalStateException("Compilation failed: " + packageName + "." + className);
		}
		return classes;
	}

	static List<java.io.File> classpath(Path classes) {
		return List.of(classes.toFile());
	}
}
