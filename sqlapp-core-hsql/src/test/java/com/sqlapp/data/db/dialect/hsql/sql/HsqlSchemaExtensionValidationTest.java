package com.sqlapp.data.db.dialect.hsql.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.db.sql.SqlFactory;
import com.sqlapp.data.schemas.*;

class HsqlSchemaExtensionValidationTest extends AbstractHsql2_1_0SqlFactoryTest {
	private Table table() {
		Table table = new Table("items");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		return table;
	}

	@Test
	void temporaryAndOrdinaryCreateUseTheSameStorageAndLayoutValidation() {
		List<Consumer<Table>> changes = List.of(t -> t.setClustering(Clustering.byColumns("id")),
				t -> t.setDistribution(Distribution.hash("id")),
				t -> t.setPartitioning(new Partitioning().setExpression("id % 2")),
				t -> t.setStorageManagement("EXTERNAL"), t -> t.setTableFormat("DELTA"),
				t -> t.setFileFormat("PARQUET"), t -> t.setStorageLocation("s3://example/items"));
		for (var change : changes) {
			Table table = table();
			change.accept(table);
			for (SqlType type : List.of(SqlType.CREATE, SqlType.CREATE_TEMPORARY)) {
				assertThrows(UnsupportedOperationException.class, () -> sqlFactoryRegistry.createSql(table, type));
				SqlFactory<Table> factory = sqlFactoryRegistry.getSqlFactory(table, type);
				assertThrows(UnsupportedOperationException.class, () -> factory.createSql(table));
			}
		}
	}

	@Test
	void temporaryCreateCannotTurnAnInformationalKeyIntoAnEnforcedKey() {
		Table table = table();
		UniqueConstraint key = new UniqueConstraint("uq", false);
		key.addColumn("id");
		key.setEnforced(false);
		table.getConstraints().add(key);
		assertThrows(UnsupportedOperationException.class,
				() -> sqlFactoryRegistry.createSql(table, SqlType.CREATE_TEMPORARY));
		key.setEnforced(null);
		assertDoesNotThrow(() -> sqlFactoryRegistry.createSql(table, SqlType.CREATE_TEMPORARY));
	}
}
