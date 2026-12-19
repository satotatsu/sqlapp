/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.hsql.Hsql;
import com.sqlapp.data.db.sql.NativeUpsertStrategy;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Sequence;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.client.WriteEntities.Employee;
import com.sqlapp.jdbc.client.WriteEntities.EmployeeRecord;
import com.sqlapp.jdbc.client.WriteEntities.OrderLine;

class SqlWriteHsqlTest {

	record Line(int orderId, int lineNo, String item, Integer qty) {
	}

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.hsql();
		final Catalog catalog = WriteFixture.catalog();
		final SqlappJdbcClient plain = SqlappJdbcClient.builder(database).build();
		assertTrue(plain.dialect() instanceof Hsql);
		WriteFixture.create(database, plain.dialect(), catalog);
		jdbc = SqlappJdbcClient.builder(database).schema(catalog)
				.register(Employee.class, EmployeeRecord.class, OrderLine.class).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private List<Line> lines() {
		return jdbc.sql("SELECT \"order_id\", \"line_no\", \"item\", \"qty\" FROM \"order_line\""
				+ " ORDER BY \"order_id\", \"line_no\"").query(Line.class).list();
	}

	@Test
	void insertAndBatchInsertReturnGeneratedKeys() {
		final Employee single = new Employee(null, "H1", "a", null, null);
		jdbc.insert(single);
		assertNotNull(single.getId());
		final List<Employee> batch = List.of(new Employee(null, "H2", "b", null, null),
				new Employee(null, "H3", "c", null, null), new Employee(null, "H4", "d", null, null));
		final WriteResult<Employee> result = jdbc.batchInsert(batch);
		assertEquals(3, result.getEntries().size());
		final List<Long> ids = jdbc.sql("SELECT \"id\" FROM \"employee\" WHERE \"code\" <> 'H1' ORDER BY \"code\"")
				.query(Long.class).list();
		assertEquals(ids, batch.stream().map(Employee::getId).toList());
		final EmployeeRecord record = new EmployeeRecord(null, "H5", "e", null, null);
		assertNotNull(jdbc.insert(record).generatedValuesOf(record).get("id"));
	}

	@Test
	void crudAndMergeOnCompositeKey() {
		jdbc.batchInsert(List.of(new OrderLine(1, 1, "pen", 1), new OrderLine(1, 2, "ink", 1)));
		assertEquals(1L, jdbc.update(new OrderLine(1, 1, "pencil", 2)).getKnownAffectedCount());
		final WriteResult<OrderLine> merged = jdbc
				.batchMerge(List.of(new OrderLine(1, 2, "ink", 5), new OrderLine(2, 1, "pad", 1)));
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, merged.getUpsertStrategy());
		assertEquals(1L, jdbc.delete(new OrderLine(1, 1, null, null)).getKnownAffectedCount());
		assertEquals(List.of(new Line(1, 2, "ink", 5), new Line(2, 1, "pad", 1)), lines());
	}

	@Test
	void mergeOnUniqueKey() {
		final Employee employee = new Employee(null, "U1", "a", 1, null);
		jdbc.insert(employee);
		jdbc.merge(new Employee(null, "U1", "b", 2, "x"), WriteOptions.defaults().matchKey("code"));
		jdbc.merge(new Employee(null, "U2", "c", 3, null), WriteOptions.defaults().matchKey("code"));
		assertEquals(List.of("b", "c"),
				jdbc.sql("SELECT \"name\" FROM \"employee\" ORDER BY \"code\"").query(String.class).list());
		assertEquals(employee.getId(),
				jdbc.sql("SELECT \"id\" FROM \"employee\" WHERE \"code\" = 'U1'").query(Long.class).single());
	}

	@DbTable("seq_parent")
	public static class SeqParent {
		@DbId
		@DbGenerated
		public Long id;
		public String name;
		@DbChildren
		public List<SeqChild> children = new java.util.ArrayList<>();

		public SeqParent() {
		}

		SeqParent(final String name, final SeqChild... children) {
			this.name = name;
			this.children.addAll(List.of(children));
		}
	}

	@DbTable("seq_child")
	public static class SeqChild {
		@DbId
		@DbGenerated
		public Long id;
		public Long parentId;
		public String label;

		public SeqChild() {
		}

		SeqChild(final String label) {
			this.label = label;
		}
	}

	@Test
	void sequencePreallocationWorksForInsertBatchAndTree() throws Exception {
		database.execute("CREATE SEQUENCE \"seq_parent_seq\" AS BIGINT START WITH 100 INCREMENT BY 1",
				"CREATE SEQUENCE \"seq_child_seq\" AS BIGINT START WITH 500 INCREMENT BY 1",
				"CREATE TABLE \"seq_parent\" (\"id\" BIGINT PRIMARY KEY, \"name\" VARCHAR(50) NOT NULL)",
				"CREATE TABLE \"seq_child\" (\"id\" BIGINT PRIMARY KEY, \"parent_id\" BIGINT NOT NULL,"
						+ " \"label\" VARCHAR(50) NOT NULL,"
						+ " CONSTRAINT \"fk_seq_child_parent\" FOREIGN KEY (\"parent_id\") REFERENCES \"seq_parent\" (\"id\"))");
		final Schema schema = new Schema();
		schema.getSequences().add(new Sequence("seq_parent_seq"));
		schema.getSequences().add(new Sequence("seq_child_seq"));
		final Table parent = new Table("seq_parent");
		parent.getColumns()
				.add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true).setSequenceName("seq_parent_seq"));
		parent.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(50).setNotNull(true));
		parent.setPrimaryKey("pk_seq_parent", parent.getColumns().get("id"));
		final Table child = new Table("seq_child");
		child.getColumns()
				.add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true).setSequenceName("seq_child_seq"));
		child.getColumns().add(new Column("parent_id").setDataType(DataType.BIGINT).setNotNull(true));
		child.getColumns().add(new Column("label").setDataType(DataType.VARCHAR).setLength(50).setNotNull(true));
		child.setPrimaryKey("pk_seq_child", child.getColumns().get("id"));
		child.getConstraints().addForeignKeyConstraint("fk_seq_child_parent", child.getColumns().get("parent_id"),
				parent.getColumns().get("id"));
		schema.getTables().add(parent);
		schema.getTables().add(child);
		final SqlappJdbcClient seqClient = SqlappJdbcClient.builder(database).schema(schema)
				.register(SeqParent.class, SeqChild.class).build();

		final SeqParent single = new SeqParent("one");
		final WriteResult<SeqParent> singleRes = seqClient.insert(single);
		assertEquals(100L, single.id);
		assertEquals(100L, singleRes.generatedValuesOf(single).get("id"));

		final List<SeqParent> batch = List.of(new SeqParent("two"), new SeqParent("three"));
		final WriteResult<SeqParent> batchRes = seqClient.batchInsert(batch);
		assertEquals(List.of(101L, 102L), batch.stream().map(p -> p.id).toList());
		assertEquals(102L, batchRes.generatedValuesOf(batch.get(1)).get("id"));

		final SeqParent tree = new SeqParent("root", new SeqChild("a"), new SeqChild("b"));
		final TreeWriteResult treeRes = seqClient.insertTree(tree);
		assertEquals(TransactionOutcome.COMMITTED, treeRes.getTransactionOutcome());
		assertEquals(103L, tree.id);
		assertEquals(List.of(500L, 501L), tree.children.stream().map(c -> c.id).toList());
		assertEquals(List.of(103L, 103L), tree.children.stream().map(c -> c.parentId).toList());
	}
}
