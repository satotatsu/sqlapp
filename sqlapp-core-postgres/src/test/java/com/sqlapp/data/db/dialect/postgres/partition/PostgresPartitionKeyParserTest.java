package com.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionKeyParser.Element;

class PostgresPartitionKeyParserTest {

	@Test
	void readsColumns() {
		assertEquals(List.of(new Element("a", "a"), new Element("b", "b")),
				PostgresPartitionKeyParser.parse("RANGE (a, b)"));
	}

	@Test
	void readsQuotedColumnWithCollation() {
		assertEquals(List.of(new Element("\"Case Key\" COLLATE \"C\"", "Case Key")),
				PostgresPartitionKeyParser.parse("LIST (\"Case Key\" COLLATE \"C\")"));
		assertEquals(List.of(new Element("\"a\"\"b\"", "a\"b")), PostgresPartitionKeyParser.parse("LIST (\"a\"\"b\")"));
	}

	@Test
	void readsOperatorClass() {
		assertEquals(List.of(new Element("name text_pattern_ops", "name")),
				PostgresPartitionKeyParser.parse("RANGE (name text_pattern_ops)"));
	}

	@Test
	void keepsExpressions() {
		assertEquals(List.of(new Element("(abs(id))", null), new Element("\"Case Key\" COLLATE \"C\"", "Case Key")),
				PostgresPartitionKeyParser.parse("RANGE ((abs(id)), \"Case Key\" COLLATE \"C\")"));
		assertEquals(List.of(new Element("created_at", "created_at"), new Element("(lower((name)::text))", null)),
				PostgresPartitionKeyParser.parse("RANGE (created_at, (lower((name)::text)))"));
	}

	@Test
	void returnsEmptyForUnreadableDefinition() {
		assertTrue(PostgresPartitionKeyParser.parse(null).isEmpty());
		assertTrue(PostgresPartitionKeyParser.parse("RANGE").isEmpty());
	}
}
