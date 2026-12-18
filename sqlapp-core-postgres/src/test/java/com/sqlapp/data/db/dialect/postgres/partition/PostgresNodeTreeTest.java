package com.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.postgres.partition.PostgresNodeTree.Atom;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresNodeTree.Node;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresNodeTree.NodeList;

class PostgresNodeTreeTest {

	@Test
	void readsNodesListsAtomsAndNulls() {
		NodeList list = (NodeList) PostgresNodeTree
				.parse("({VAR :varno 1 :varnullingrels (b) :name a\\ b :empty \"\" :none <> :value 3 [ 1 2 3 ]})");
		Node node = (Node) list.items().get(0);
		assertEquals("VAR", node.type());
		assertEquals(1, node.number("varno"));
		assertEquals(List.of(new Atom("b")), node.list("varnullingrels").items());
		assertEquals("a b", node.atom("name"));
		assertEquals("", node.atom("empty"));
		assertNull(node.value("none"));
		assertEquals(6, node.values("value").size());
	}

	@Test
	void rejectsBrokenText() {
		for (String text : List.of("", "({VAR :varno 1", "({VAR :varno 1})}", "({:varno 1})", "({VAR 1})",
				"({VAR :a 1 :a 2})", "x\\")) {
			assertThrows(PostgresNodeTree.FormatException.class, () -> PostgresNodeTree.parse(text), text);
		}
	}

	@Test
	void reportsMissingAndMistypedFields() {
		Node node = (Node) PostgresNodeTree.parse("{CONST :constisnull maybe :consttype x}");
		assertThrows(PostgresNodeTree.FormatException.class, () -> node.value("constvalue"));
		assertThrows(PostgresNodeTree.FormatException.class, () -> node.bool("constisnull"));
		assertThrows(PostgresNodeTree.FormatException.class, () -> node.number("consttype"));
	}
}
