package com.sqlapp.data.db.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;

class TableOptionsDslTest {

	@Test
	void fixedValuesAndRulesUseTheSamePolicies() {
		TableOptions options = new TableOptions();
		Table small = new Table("SMALL");
		Table large = new Table("LARGE_TABLE");
		options.commitPerTable(true);
		options.dmlBatchSize(500);
		options.optimisticLockColumn("VERSION_NO");
		assertTrue(options.getCommitPerTable().test(large));
		assertEquals(500, options.getDmlBatchSize().apply(large));
		assertTrue(options.getOptimisticLockColumn().test(new Column("version_no")));
		assertFalse(options.getOptimisticLockColumn().test(new Column("other")));

		options.commitPerTable(table -> !"LARGE_TABLE".equals(table.getName()));
		options.dmlBatchSize(table -> "LARGE_TABLE".equals(table.getName()) ? 100 : 500);
		options.optimisticLockColumn(column -> "revision".equals(column.getName()));
		assertTrue(options.getCommitPerTable().test(small));
		assertFalse(options.getCommitPerTable().test(large));
		assertEquals(500, options.getDmlBatchSize().apply(small));
		assertEquals(100, options.getDmlBatchSize().apply(large));
		assertTrue(options.getOptimisticLockColumn().test(new Column("revision")));
		assertFalse(options.getOptimisticLockColumn().test(new Column("version_no")));
	}

}
