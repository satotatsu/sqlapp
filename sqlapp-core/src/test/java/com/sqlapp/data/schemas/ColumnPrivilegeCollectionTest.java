/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ColumnPrivilegeCollectionTest {

	private static ColumnPrivilege privilege(String schema, String table, String column) {
		return new ColumnPrivilege().setSchemaName(schema).setTableName(table).setColumnName(column)
				.setGranteeName("READER").setGrantorName("OWNER").setPrivilege("SELECT");
	}

	private static ColumnPrivilege scan(ColumnPrivilegeCollection privileges, ColumnPrivilege query) {
		for (var item : privileges)
			if (item.like(query))
				return item;
		return null;
	}

	@Test
	void bulkLookupRetainsLikeSemanticsAndFirstMatch() {
		var input = new ArrayList<ColumnPrivilege>();
		var first = privilege("APP", "T", "C");
		input.add(first);
		input.add(first.clone().setGrantorName("OTHER").setGrantable(true).setPrivilege("select"));
		input.add(first.clone().setGranteeName("OTHER"));
		input.add(first.clone().setPrivilege("UPDATE"));
		input.add(first.clone().setSpecificName("SPECIFIC"));
		input.add(privilege("app", "T", "C"));
		input.add(privilege("APP", "t", "C"));
		input.add(privilege("APP", "T", "c"));
		input.add(privilege(null, null, null));
		input.add(privilege(null, null, null));
		var expected = new Catalog().getColumnPrivileges();
		for (var item : input) {
			var copy = item.clone();
			if (scan(expected, copy) == null)
				expected.add(copy);
		}
		var actual = new Catalog().getColumnPrivileges();
		assertTrue(actual.addAll(input));
		assertEquals(expected.size(), actual.size());
		for (int i = 0; i < expected.size(); i++) {
			assertEquals(expected.get(i), actual.get(i));
			assertSame(actual, actual.get(i).getParent());
			assertEquals(i, actual.get(i).getOrdinal());
		}
		assertSame(first, actual.get(0));
		assertFalse(actual.addAll(input));
	}

	@Test
	void eachBatchReflectsMutationsAndRemovals() {
		var privileges = new Catalog().getColumnPrivileges();
		var first = privilege("APP", "T", "OLD");
		privileges.addAll(List.of(first));
		first.setColumnName("NEW");
		assertTrue(privileges.addAll(List.of(privilege("APP", "T", "OLD"))));
		assertFalse(privileges.addAll(List.of(privilege("APP", "T", "NEW"))));
		privileges.remove(first);
		assertTrue(privileges.addAll(List.of(privilege("APP", "T", "NEW"))));
		assertNotSame(first, privileges.find(privilege("APP", "T", "NEW")));
	}

	@Test
	void indexedOverloadPreservesFilteringAndDuplicateSuppression() {
		var privileges = new Catalog().getColumnPrivileges();
		privileges.setAddDbObjectPredicate(
				(collection, item) -> !"SKIP".equals(((ColumnPrivilege) item).getColumnName()));
		var allowed = privilege("APP", "T", "C");
		assertTrue(privileges.addAll(0, List.of(allowed, allowed.clone(), privilege("APP", "T", "SKIP"))));
		assertEquals(1, privileges.size());
		assertSame(allowed, privileges.get(0));
		assertFalse(privileges.addAll(0, privileges));
		assertNull(privileges.find(null));
	}

	@Test
	@Timeout(value = 10, unit = TimeUnit.SECONDS)
	void bulkLoadAvoidsScanningAllPreviouslyLoadedColumns() {
		var input = new ArrayList<ColumnPrivilege>();
		for (int i = 0; i < 5_000; i++)
			input.add(privilege("APP", "T" + i, "C"));
		var privileges = new Catalog().getColumnPrivileges();
		assertTrue(privileges.addAll(input));
		assertEquals(5_000, privileges.size());
		assertFalse(privileges.addAll(input));
	}

	@Test
	@Timeout(value = 10, unit = TimeUnit.SECONDS)
	void repeatedFindUsesTheIndexOutsideBulkAddition() {
		var input = new ArrayList<ColumnPrivilege>();
		for (int i = 0; i < 5_000; i++)
			input.add(privilege("APP", "T" + i, "C"));
		var privileges = new Catalog().getColumnPrivileges();
		privileges.addAll(input);
		for (int pass = 0; pass < 2; pass++)
			for (var item : input)
				assertSame(item, privileges.find(item.clone()));
	}

	@Test
	void identitySettersInvalidateAnAlreadyBuiltIndex() {
		var privileges = new Catalog().getColumnPrivileges();
		var item = privilege("APP", "T", "C");
		privileges.add(item);
		List<Consumer<ColumnPrivilege>> changes = List.of(p -> p.setSchemaName("OTHER"), p -> p.setTableName("OTHER"),
				p -> p.setObjectName("THIRD"), p -> p.setColumnName("OTHER"), p -> p.setSchemaName(null),
				p -> p.setObjectName(null), p -> p.setColumnName(null));
		for (var change : changes) {
			var before = item.clone();
			assertSame(item, privileges.find(before));
			change.accept(item);
			assertNull(privileges.find(before));
			assertSame(item, privileges.find(item.clone()));
		}
	}

	@Test
	void nonIndexedPropertiesStillUseCurrentLikeRules() {
		var privileges = new Catalog().getColumnPrivileges();
		var item = privilege("APP", "T", "C");
		privileges.add(item);
		List<Consumer<ColumnPrivilege>> changes = List.of(p -> p.setGranteeName("OTHER"), p -> p.setPrivilege("UPDATE"),
				p -> p.setSpecificName("SPECIFIC"));
		for (var change : changes) {
			var before = item.clone();
			assertSame(item, privileges.find(before));
			change.accept(item);
			assertNull(privileges.find(before));
			assertSame(item, privileges.find(item.clone()));
		}
		item.setPrivilege("update").setGrantorName("OTHER").setGrantable(true);
		assertSame(item, privileges.find(item.clone().setPrivilege("UPDATE").setGrantable(false)));
	}

	static Stream<Arguments> mutations() {
		return Stream.of(mutation("add", c -> c.add(privilege("APP", "T", "NEW"))),
				mutation("indexed add", c -> c.add(0, privilege("APP", "T", "NEW"))),
				mutation("addAll", c -> c.addAll(List.of(privilege("APP", "T", "NEW")))),
				mutation("indexed addAll", c -> c.addAll(0, List.of(privilege("APP", "T", "NEW")))),
				mutation("remove", c -> c.remove(0)), mutation("remove object", c -> c.remove(c.get(0))),
				mutation("removeIf", c -> c.removeIf(p -> "A".equals(p.getColumnName()))),
				mutation("removeAll", c -> c.removeAll(List.of(c.get(0)))),
				mutation("retainAll", c -> c.retainAll(List.of(c.get(1)))),
				mutation("clear", ColumnPrivilegeCollection::clear),
				mutation("set", c -> c.set(0, privilege("APP", "T", "NEW"))), mutation("iterator remove", c -> {
					var i = c.iterator();
					i.next();
					i.remove();
				}), mutation("listIterator remove", c -> {
					var i = c.listIterator();
					i.next();
					i.remove();
				}), mutation("listIterator set", c -> {
					var i = c.listIterator();
					i.next();
					i.set(privilege("APP", "T", "NEW"));
				}), mutation("listIterator add", c -> c.listIterator().add(privilege("APP", "T", "NEW"))),
				mutation("subList clear", c -> c.subList(0, 1).clear()),
				mutation("subList set", c -> c.subList(0, 1).set(0, privilege("APP", "T", "NEW"))),
				mutation("subList add", c -> c.subList(0, 1).add(0, privilege("APP", "T", "NEW"))),
				mutation("replaceAll", c -> c.replaceAll(p -> p.clone().setColumnName("NEW"))),
				mutation("sort", ColumnPrivilegeCollection::sort),
				mutation("comparator sort",
						c -> c.sort(Comparator.comparing(ColumnPrivilege::getGrantorName).reversed())),
				mutation("reverse", Collections::reverse));
	}

	private static Arguments mutation(String name, Consumer<ColumnPrivilegeCollection> operation) {
		return Arguments.of(name, operation);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("mutations")
	void mutationsRetainLinearLookupResults(String name, Consumer<ColumnPrivilegeCollection> operation) {
		var privileges = new Catalog().getColumnPrivileges();
		var first = privilege("APP", "T", "A");
		privileges.addAll(List.of(first, privilege("APP", "T", "B")));
		privileges.add(first.clone().setGrantorName("Z")); // Same lookup key; order decides the first match.
		var queries = new ArrayList<ColumnPrivilege>();
		privileges.forEach(p -> queries.add(p.clone()));
		queries.forEach(q -> assertSame(scan(privileges, q), privileges.find(q)));
		operation.accept(privileges);
		privileges.forEach(p -> queries.add(p.clone()));
		queries.add(privilege("APP", "T", "MISSING"));
		for (var query : queries)
			assertSame(scan(privileges, query), privileges.find(query), name);
	}

	@Test
	void cloneAndSerializationRebuildIndependentLookups() throws Exception {
		var original = new ColumnPrivilegeCollection();
		var item = privilege("APP", "T", "C");
		original.add(item);
		assertSame(item, original.find(item.clone()));
		var bytes = new ByteArrayOutputStream();
		try (var output = new ObjectOutputStream(bytes)) {
			output.writeObject(original);
		}
		ColumnPrivilegeCollection restored;
		try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
			restored = (ColumnPrivilegeCollection) input.readObject();
		}
		for (var copy : List.of(original.clone(), restored)) {
			var copiedItem = copy.find(item.clone());
			assertNotNull(copiedItem);
			assertNotSame(item, copiedItem);
			assertSame(copy, copiedItem.getParent());
			copiedItem.setColumnName("NEW");
			assertNull(copy.find(item.clone()));
			assertSame(copiedItem, copy.find(privilege("APP", "T", "NEW")));
			copy.remove(copiedItem);
			assertNull(copy.find(privilege("APP", "T", "NEW")));
			copy.add(privilege("APP", "T", "NEW"));
			assertNotNull(copy.find(privilege("APP", "T", "NEW")));
		}
		assertSame(item, original.find(item.clone()));
	}

	@Test
	void xmlLoadKeepsLookupsCurrent() throws Exception {
		var catalog = new Catalog("TEST");
		var privileges = catalog.getColumnPrivileges();
		var item = privilege("APP", "T", "OLD");
		privileges.add(item);
		assertSame(item, privileges.find(item.clone()));
		assertNull(privileges.find(privilege("APP", "T", "NEW")));
		var replacement = new Catalog("TEST");
		replacement.getColumnPrivileges().add(privilege("APP", "T", "NEW"));
		catalog.loadXml(new StringReader(replacement.asXml()));
		var loaded = catalog.getColumnPrivileges();
		// Loading XML merges collections; existing privileges are retained.
		assertSame(item, loaded.find(item.clone()));
		var newItem = loaded.find(privilege("APP", "T", "NEW"));
		assertNotNull(newItem);
		newItem.setSchemaName("OTHER");
		assertNull(loaded.find(privilege("APP", "T", "NEW")));
		assertSame(newItem, loaded.find(privilege("OTHER", "T", "NEW")));
	}

	@Test
	void failedSortDoesNotRetainAnEarlierCandidateOrder() {
		var privileges = new Catalog().getColumnPrivileges();
		for (var grantor : List.of("D", "C", "A", "E", "B"))
			privileges.add(privilege("APP", "T", "C").setGrantorName(grantor));
		var query = privilege("APP", "T", "C");
		assertSame(privileges.get(0), privileges.find(query));
		var comparisons = new AtomicInteger();
		assertThrows(IllegalStateException.class, () -> privileges.sort((left, right) -> {
			privileges.find(query);
			if (comparisons.incrementAndGet() == 5)
				throw new IllegalStateException("failed comparison");
			return left.getGrantorName().compareTo(right.getGrantorName());
		}));
		assertSame(scan(privileges, query), privileges.find(query));
	}
}
