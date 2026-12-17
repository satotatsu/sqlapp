/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-elk-svg.
 *
 * sqlapp-elk-svg is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.sqlapp.elk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.elk.util.EdgeUtils;

class TableSvgRenderingTest {

	private static final String SVG = "http://www.w3.org/2000/svg";
	private static final String XHTML = "http://www.w3.org/1999/xhtml";

	@Test
	void searchMetadataResolvesEveryEdgeAndDistinguishesQualifiedNames() throws Exception {
		for (SVGDrawMode mode : SVGDrawMode.values()) {
			for (NameMode names : NameMode.values()) {
				Schema first = new Schema("a.b<&\"'");
				Schema second = new Schema("a");
				Catalog catalog = new Catalog("db<&\"'");
				catalog.getSchemas().add(first);
				catalog.getSchemas().add(second);
				Table parent = table("c", "ID");
				parent.setDisplayName("親<&\"'");
				parent.getColumns().add(new Column("OTHER").setDataType(DataType.INT));
				Table child = table("b<&\"'.c", "ID");
				child.getColumns().add(new Column("OTHER").setDataType(DataType.INT));
				Table isolated = table("孤立", "ID");
				first.getTables().add(parent);
				second.getTables().add(child);
				second.getTables().add(isolated);
				child.getInherits().add(isolated);
				child.getConstraints().addForeignKeyConstraint("COMPOSITE", child.getColumns().toArray(Column[]::new),
						parent.getColumns().toArray(Column[]::new));
				child.getConstraints().addForeignKeyConstraint("PARALLEL", child.getColumns().get(0),
						parent.getColumns().get(0));
				parent.getConstraints().addForeignKeyConstraint("SELF", parent.getColumns().get(1),
						parent.getColumns().get(0));
				parent.getConstraints().addForeignKeyConstraint("CYCLE", parent.getColumns().get(0),
						child.getColumns().get(0));
				TableSvgCreator creator = new TableSvgCreator(mode, names);
				for (String image : List.of(creator.generateSchemaSvg(List.of(first, second)).getImage(),
						creator.generateSvg(List.of(parent, child, isolated)).getImage())) {
					Document document = parse(image);
					Set<String> keys = new HashSet<>();
					var groups = document.getElementsByTagNameNS(SVG, "g");
					for (int i = 0; i < groups.getLength(); i++) {
						Element group = (Element) groups.item(i);
						if (group.hasAttribute("data-table-key")) {
							assertTrue(keys.add(group.getAttribute("data-table-key")));
							if (group.getAttribute("data-table-name").equals("c")) {
								assertEquals("親<&\"'", group.getAttribute("data-logical-name"));
								assertEquals(first.getName(), group.getAttribute("data-schema-name"));
								assertEquals(catalog.getName(), group.getAttribute("data-catalog-name"));
							}
						}
					}
					assertEquals(3, keys.size());
					int edges = 0;
					for (int i = 0; i < groups.getLength(); i++) {
						Element group = (Element) groups.item(i);
						if (group.hasAttribute("data-source")) {
							assertTrue(keys.contains(group.getAttribute("data-source")));
							assertTrue(keys.contains(group.getAttribute("data-target")));
							edges++;
						}
					}
					assertEquals(5, edges);
				}
			}
		}
	}

	@Test
	void escapesNamesColumnDetailsAndLinksWithoutChangingText() throws Exception {
		for (SVGDrawMode mode : SVGDrawMode.values()) {
			for (NameMode names : NameMode.values()) {
				Table table = table("T<&\"'", "C<&\"'");
				table.setDisplayName("論理<&\"'");
				table.getColumns().get(0).setDisplayName("列<&\"'");
				table.getColumns().get(0).setCheck("ID < 10 AND ID > 0");
				table.getColumns().get(0).setDefaultValue("'a&b'");
				TableSvgCreator creator = new TableSvgCreator(mode, names);
				String url = "table.html?a='x'&b=\"y\"";
				creator.setUrlFunction(t -> url);
				Document document = parse(creator.generateSvg(List.of(table)).getImage());
				assertEquals(url, ((Element) document.getElementsByTagNameNS(XHTML, "a").item(0)).getAttribute("href"));
				String text = document.getDocumentElement().getTextContent();
				assertTrue(text.contains(names.getName(table)));
				assertTrue(text.contains(names.getName(table.getColumns().get(0))));
				if (mode == SVGDrawMode.NORMAL) {
					assertTrue(text.contains("ID < 10 AND ID > 0"));
					assertTrue(text.contains("'a&b'"));
				}
			}
		}
	}

	@Test
	void schemaNamesAreEscapedAndNeverUsedAsFormatStrings() throws Exception {
		Schema schema = new Schema("S%NAME<&\"'");
		schema.getTables().add(table("T", "ID"));
		Document document = parse(new TableSvgCreator().generateSchemaSvg(List.of(schema)).getImage());
		Element group = (Element) document.getElementsByTagNameNS(SVG, "g").item(0);
		assertEquals(schema.getName(), group.getAttribute("data-schema"));
		assertEquals("sqlapp-elk-schema-0-S_NAME____", group.getAttribute("id"));
		assertEquals(schema.getName(), document.getElementsByTagNameNS(SVG, "text").item(0).getTextContent());
	}

	@Test
	void numericOutputIsIndependentOfFormattingLocale() throws Exception {
		Locale original = Locale.getDefault(Locale.Category.FORMAT);
		try {
			Locale.setDefault(Locale.Category.FORMAT, Locale.GERMANY);
			for (SVGDrawMode mode : SVGDrawMode.values()) {
				Schema a = new Schema("A");
				Schema b = new Schema("B");
				Table parent = table("PARENT", "ID");
				Table child = table("CHILD", "ID");
				Table other = table("OTHER", "ID");
				a.getTables().add(parent);
				a.getTables().add(child);
				b.getTables().add(other);
				child.getConstraints().addForeignKeyConstraint("FK_LOCAL", child.getColumns().get(0),
						parent.getColumns().get(0));
				other.getConstraints().addForeignKeyConstraint("FK_CROSS", other.getColumns().get(0),
						parent.getColumns().get(0));
				TableSvgCreator creator = new TableSvgCreator(mode);
				for (String image : List.of(creator.generateSvg(List.of(parent, child)).getImage(),
						creator.generateSchemaSvg(List.of(a, b)).getImage())) {
					Document document = parse(image);
					var elements = document.getElementsByTagName("*");
					for (int i = 0; i < elements.getLength(); i++) {
						Element element = (Element) elements.item(i);
						for (String attribute : List.of("x", "y", "width", "height")) {
							if (element.hasAttribute(attribute)) {
								assertTrue(Double.isFinite(Double.parseDouble(element.getAttribute(attribute))));
							}
						}
						if (element.hasAttribute("d")) {
							assertTrue(element.getAttribute("d").matches("[MLZmlz0-9.,\\s-]+"));
							assertFalse(element.getAttribute("d").matches("(?s).*\\d,\\d+,\\d.*"));
						}
						if (element.hasAttribute("style")) {
							assertFalse(element.getAttribute("style").matches("(?s).*\\d,\\d+px.*"));
						}
						if (element.getLocalName().equals("tspan")) {
							assertTrue(element.getAttribute("dy").matches("[0-9]+(?:\\.[0-9]+)?em"));
						}
					}
				}
			}
		} finally {
			Locale.setDefault(Locale.Category.FORMAT, original);
		}
	}

	@Test
	void disablingFilterKeepsRowCountHeightAndEdgePositionsConsistent() throws Exception {
		Table table = table("T", "FIRST");
		table.getColumns().add(new Column("SECOND").setDataType(DataType.INT));
		TableSvgCreator creator = new TableSvgCreator(SVGDrawMode.SIMPLE);
		creator.setTableNodeConsumer(node -> {
			node.setColumnFilter(c -> false);
			node.setColumnFilterEnabled(false);
			assertEquals(2, node.getColumnSize());
			assertEquals(List.copyOf(table.getColumns()), node.getColumns());
			assertEquals(TableSvgCreator.HEADER_HEIGHT + TableSvgCreator.ROW_HEIGHT * 1.5,
					EdgeUtils.calulucateY(node, List.of(table.getColumns().get(1))));
		});
		Document document = parse(creator.generateSvg(List.of(table)).getImage());
		Element body = (Element) document.getElementsByTagNameNS(SVG, "foreignObject").item(0);
		assertTrue(Double.parseDouble(body.getAttribute("height")) >= TableSvgCreator.HEADER_HEIGHT
				+ 2 * TableSvgCreator.ROW_HEIGHT);
		assertTrue(body.getTextContent().contains("FIRST"));
		assertTrue(body.getTextContent().contains("SECOND"));
	}

	@Test
	void canvasContainsSchemaBackgroundsIncludingEmptySchemas() throws Exception {
		for (double padding : List.of(20.0, 30.0, 60.0)) {
			for (boolean populated : List.of(false, true)) {
				Schema schema = new Schema("S");
				if (populated) {
					schema.getTables().add(table("T", "ID"));
				}
				TableSvgCreator creator = new TableSvgCreator();
				creator.setPadding(padding);
				var result = creator.generateSchemaSvg(List.of(schema, new Schema("EMPTY")));
				Document document = parse(result.getImage());
				var groups = document.getElementsByTagNameNS(SVG, "g");
				for (int i = 0; i < groups.getLength(); i++) {
					Element group = (Element) groups.item(i);
					if (!group.hasAttribute("id")) {
						continue;
					}
					String[] offset = group.getAttribute("transform").replace("translate(", "").replace(")", "")
							.split(",");
					Element rect = (Element) group.getElementsByTagNameNS(SVG, "rect").item(0);
					assertTrue(Double.parseDouble(offset[0]) + Double.parseDouble(rect.getAttribute("width")) < result
							.getTotalWidth());
					assertTrue(Double.parseDouble(offset[1]) + Double.parseDouble(rect.getAttribute("height")) < result
							.getTotalHeight());
				}
			}
		}
	}

	@Test
	void schemaHeadersFollowNameModeInBothDrawingModes() throws Exception {
		Schema schema = new Schema("PHYSICAL");
		schema.setDisplayName("論理<&");
		schema.getTables().add(table("T", "ID"));
		for (SVGDrawMode mode : SVGDrawMode.values()) {
			for (NameMode names : NameMode.values()) {
				Document document = parse(
						new TableSvgCreator(mode, names).generateSchemaSvg(List.of(schema)).getImage());
				assertEquals(names.getName(schema),
						document.getElementsByTagNameNS(SVG, "text").item(0).getTextContent());
			}
		}
	}

	@Test
	void elementIdsAreUniqueAndEveryMarkerReferenceResolves() throws Exception {
		for (SVGDrawMode mode : SVGDrawMode.values()) {
			// Schema names equal to marker names, a duplicate name and non-ASCII names.
			List<Schema> schemas = new ArrayList<>();
			for (String name : List.of("one", "many", "one", "sqlapp-elk-one", "スキーマ 1", "inherits")) {
				schemas.add(new Schema(name));
			}
			Table parent = table("PARENT", "ID");
			parent.setPrimaryKey("PK_PARENT", parent.getColumns().get(0));
			Table child = table("CHILD", "ID");
			Table other = table("OTHER", "ID");
			child.getConstraints().addForeignKeyConstraint("FK_LOCAL", child.getColumns().get(0),
					parent.getColumns().get(0));
			other.getConstraints().addForeignKeyConstraint("FK_CROSS", other.getColumns().get(0),
					parent.getColumns().get(0));
			schemas.get(0).getTables().add(parent);
			schemas.get(0).getTables().add(child);
			schemas.get(2).getTables().add(other);
			TableSvgCreator creator = new TableSvgCreator(mode);
			for (String image : List.of(creator.generateSchemaSvg(schemas).getImage(),
					creator.generateSvg(List.of(parent, child)).getImage())) {
				Document document = parse(image);
				Set<String> ids = ids(document);
				Set<String> markers = new HashSet<>();
				var markerElements = document.getElementsByTagNameNS(SVG, "marker");
				for (int i = 0; i < markerElements.getLength(); i++) {
					markers.add(((Element) markerElements.item(i)).getAttribute("id"));
				}
				int references = 0;
				var elements = document.getElementsByTagName("*");
				for (int i = 0; i < elements.getLength(); i++) {
					Element element = (Element) elements.item(i);
					for (String attribute : List.of("marker-start", "marker-end")) {
						if (element.hasAttribute(attribute)) {
							Matcher matcher = URL.matcher(element.getAttribute(attribute));
							assertTrue(matcher.matches(), element.getAttribute(attribute));
							assertTrue(markers.contains(matcher.group(1)), matcher.group(1));
							references++;
						}
					}
				}
				assertTrue(references > 0);
				// Schema groups never use the bare schema name, which could equal a marker id.
				var groups = document.getElementsByTagNameNS(SVG, "g");
				for (int i = 0; i < groups.getLength(); i++) {
					Element group = (Element) groups.item(i);
					if (group.hasAttribute("data-schema")) {
						assertTrue(group.getAttribute("id").startsWith("sqlapp-elk-schema-"), group.getAttribute("id"));
						assertFalse(markers.contains(group.getAttribute("id")));
					}
				}
			}
		}
	}

	@Test
	void idPrefixSeparatesDiagramsEmbeddedInOnePage() throws Exception {
		Schema schema = new Schema("S");
		Table parent = table("PARENT", "ID");
		Table child = table("CHILD", "ID");
		child.getConstraints().addForeignKeyConstraint("FK", child.getColumns().get(0), parent.getColumns().get(0));
		schema.getTables().add(parent);
		schema.getTables().add(child);
		TableSvgCreator first = new TableSvgCreator();
		first.setIdPrefix("d1-");
		TableSvgCreator second = new TableSvgCreator();
		second.setIdPrefix("d2-");
		Set<String> firstIds = ids(parse(first.generateSchemaSvg(List.of(schema)).getImage()));
		Set<String> secondIds = ids(parse(second.generateSchemaSvg(List.of(schema)).getImage()));
		assertFalse(firstIds.isEmpty());
		assertTrue(firstIds.stream().allMatch(id -> id.startsWith("d1-")));
		assertTrue(secondIds.stream().allMatch(id -> id.startsWith("d2-")));
		Set<String> shared = new HashSet<>(firstIds);
		shared.retainAll(secondIds);
		assertTrue(shared.isEmpty(), shared.toString());
		TableSvgCreator creator = new TableSvgCreator();
		creator.setIdPrefix("");
		assertTrue(ids(parse(creator.generateSvg(List.of(parent, child)).getImage())).contains("one"));
		for (String invalid : Arrays.asList(null, "1a", "-a", "a b", "a'", "a\"", "a#")) {
			assertThrows(IllegalArgumentException.class, () -> creator.setIdPrefix(invalid), invalid);
		}
	}

	private static final Pattern URL = Pattern.compile("url\\(#([^)]+)\\)");

	/** Every id in the document; fails on duplicates. */
	private Set<String> ids(Document document) {
		Set<String> ids = new HashSet<>();
		var elements = document.getElementsByTagName("*");
		for (int i = 0; i < elements.getLength(); i++) {
			Element element = (Element) elements.item(i);
			if (element.hasAttribute("id")) {
				assertTrue(ids.add(element.getAttribute("id")), "duplicate id " + element.getAttribute("id"));
			}
		}
		return ids;
	}

	private Table table(String name, String columnName) {
		Table table = new Table(name);
		table.getColumns().add(new Column(columnName).setDataType(DataType.INT));
		return table;
	}

	private Document parse(String image) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setNamespaceAware(true);
		return factory.newDocumentBuilder().parse(new InputSource(new StringReader(image)));
	}
}
