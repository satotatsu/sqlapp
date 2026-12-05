package com.sqlapp.data.db.dialect.mysql.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.*;

class MySqlSchemaExtensionValidationTest {
	private Table table() {
		Table table = new Table("items");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		return table;
	}

	@ParameterizedTest
	@CsvSource({ "5,7", "8,0", "8,4", "9,0" })
	void unsupportedExtensionChangesCannotBecomeEmptyAlterPlans(int major, int minor) {
		var registry = DialectResolver.getInstance().getDialect("MySQL", major, minor, 0).createSqlFactoryRegistry();
		List<Consumer<Table>> changes = List.of(t -> t.setClustering(Clustering.byColumns("id")),
				t -> t.setDistribution(Distribution.hash("id")), t -> t.setStorageManagement("EXTERNAL"),
				t -> t.setTableFormat("DELTA"), t -> t.setFileFormat("PARQUET"),
				t -> t.setStorageLocation("s3://example/items"));
		for (var change : changes) {
			Table original = table(), target = original.clone();
			change.accept(target);
			assertThrows(UnsupportedOperationException.class,
					() -> registry.createSql(original.diff(target), SqlType.ALTER));
			assertThrows(UnsupportedOperationException.class,
					() -> registry.getSqlFactory(target, SqlType.ALTER).createDiffSql(original.diff(target)));
			assertThrows(UnsupportedOperationException.class,
					() -> registry.createSql(target.diff(original), SqlType.ALTER));
		}
	}

	@ParameterizedTest
	@CsvSource({ "5,7", "8,0", "8,4", "9,0" })
	void unchangedMetadataDoesNotBlockOrdinaryColumnChanges(int major, int minor) {
		var registry = DialectResolver.getInstance().getDialect("MySQL", major, minor, 0).createSqlFactoryRegistry();
		Table original = table().setClustering(Clustering.byColumns("id")).setFileFormat("PARQUET");
		Table target = original.clone();
		target.getColumns().add(new Column("extra").setDataType(DataType.INT));
		var operations = registry.createSql(original.diff(target), SqlType.ALTER);
		assertFalse(operations.isEmpty());
		assertTrue(operations.stream().anyMatch(op -> op.getSqlText().contains("extra")));
	}
}
