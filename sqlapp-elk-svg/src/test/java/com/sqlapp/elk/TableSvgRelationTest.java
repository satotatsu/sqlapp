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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.CascadeRule;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.TextWidthUtils;

/**
 * Structural tests for relation lines and labels. They compare positions only
 * relative to each other, never against fixed coordinates.
 */
class TableSvgRelationTest {

	private static final String SVG = "http://www.w3.org/2000/svg";
	private static final String XHTML = "http://www.w3.org/1999/xhtml";

	@Test
	void multiLineLabelsStayInsideTheirBackground() throws Exception {
		Table parent = table("PARENT", "ID");
		Table child = table("CHILD", "ID", "PARENT_ID");
		child.getConstraints().addForeignKeyConstraint("FK_CHILD_PARENT", child.getColumns().get("PARENT_ID"),
				parent.getColumns().get("ID")).setDeleteRule(CascadeRule.Cascade).setVirtual(true);
		String image = new TableSvgCreator(SVGDrawMode.NORMAL).generateSvg(List.of(parent, child)).getImage();
		write("multi-line-label.svg", image);
		Document document = parse(image);
		List<Element> labels = elements(document, SVG, "text").stream()
				.filter(e -> "edge-label".equals(e.getAttribute("class"))).toList();
		assertEquals(1, labels.size());
		Element text = labels.get(0);
		List<Element> tspans = children(text, "tspan");
		assertEquals(2, tspans.size());
		double x = number(text, "x");
		for (Element tspan : tspans) {
			assertEquals(x, number(tspan, "x"), 0.0001);
			assertEquals("1.2em", tspan.getAttribute("dy"));
		}
		assertTrue(text.getTextContent().contains("FK_CHILD_PARENT"));
		Element background = previousElement(text);
		assertEquals("rect", background.getLocalName());
		double top = number(background, "y");
		double bottom = top + number(background, "height");
		double firstBaseline = number(text, "y");
		double lastBaseline = firstBaseline + tspans.size() * TableSvgCreator.EDGE_LABEL_LINE_HEIGHT;
		assertTrue(firstBaseline - TableSvgCreator.EDGE_LABEL_FONT_SIZE * 0.8 >= top, "first line above background");
		assertTrue(lastBaseline <= bottom, "last line below background");
	}

	@Test
	void identifyingRelationsRequireAllColumnsInThePrimaryKey() throws Exception {
		Table parent = table("PARENT", "ID");
		// NOT NULL but not part of the primary key: non-identifying.
		Table reference = table("REFERENCE", "ID", "PARENT_ID");
		reference.getColumns().get("PARENT_ID").setNotNull(true);
		reference.getConstraints().addForeignKeyConstraint("FK_REFERENCE", reference.getColumns().get("PARENT_ID"),
				parent.getColumns().get("ID"));
		// The foreign key column is the primary key: identifying.
		Table detail = table("DETAIL", "PARENT_ID");
		detail.getConstraints().addForeignKeyConstraint("FK_DETAIL", detail.getColumns().get("PARENT_ID"),
				parent.getColumns().get("ID"));
		List<Table> tables = List.of(parent, reference, detail);
		TableSvgCreator creator = new TableSvgCreator(SVGDrawMode.NORMAL);
		Document document = parse(creator.generateSvg(tables).getImage());
		int solid = 0;
		int dashed = 0;
		for (Element path : elements(document, SVG, "path")) {
			if (!path.hasAttribute("marker-start")) {
				continue;
			}
			if (path.hasAttribute("stroke-dasharray")) {
				dashed++;
			} else {
				solid++;
			}
		}
		assertEquals(1, solid);
		assertEquals(1, dashed);
		String mermaid = creator.generateMermaid(tables);
		assertTrue(relationLine(mermaid, "FK_DETAIL").contains("--"));
		assertTrue(relationLine(mermaid, "FK_REFERENCE").contains(".."));
	}

	@Test
	void logicalHeaderWidthFollowsDisplayedName() throws Exception {
		String displayName = "とても長い論理名を持つテーブルの表示名";
		double required = TextWidthUtils.estimateTextWidth(displayName, TableSvgCreator.FONT_SIZE)
				+ TableSvgCreator.TABLE_NAME_PADDING;
		Table logical = table("T", "ID");
		logical.setDisplayName(displayName);
		double logicalWidth = number(first(parse(
				new TableSvgCreator(SVGDrawMode.NORMAL, NameMode.LOGICAL).generateSvg(List.of(logical)).getImage()),
				SVG, "foreignObject"), "width");
		assertTrue(logicalWidth >= required, logicalWidth + " < " + required);
		Table physical = table("T", "ID");
		physical.setDisplayName(displayName);
		double physicalWidth = number(first(parse(
				new TableSvgCreator(SVGDrawMode.NORMAL, NameMode.NORMAL).generateSvg(List.of(physical)).getImage()),
				SVG, "foreignObject"), "width");
		assertTrue(physicalWidth < required, "physical mode must not use the display name");
	}

	@Test
	void crossSchemaRelationsPointAtTheReferencingTableFromBothSides() throws Exception {
		Schema a = new Schema("A");
		Schema b = new Schema("B");
		Table a1 = table("A1", "ID", "B1_ID");
		Table a2 = table("A2", "ID");
		Table b1 = table("B1", "ID");
		Table b2 = table("B2", "ID", "A2_ID");
		a.getTables().add(a1);
		a.getTables().add(a2);
		b.getTables().add(b1);
		b.getTables().add(b2);
		a1.getConstraints().addForeignKeyConstraint("FK_A1_B1", a1.getColumns().get("B1_ID"),
				b1.getColumns().get("ID"));
		b2.getConstraints().addForeignKeyConstraint("FK_B2_A2", b2.getColumns().get("A2_ID"),
				a2.getColumns().get("ID"));
		Map<String, String[]> relations = Map.of("FK_A1_B1", new String[] { "B1", "A1" }, "FK_B2_A2",
				new String[] { "A2", "B2" });

		String image = new TableSvgCreator(SVGDrawMode.NORMAL).generateSchemaSvg(List.of(a, b)).getImage();
		write("cross-schema-both-directions.svg", image);
		Document document = parse(image);
		Map<String, double[]> bounds = tableBounds(document);
		Set<Boolean> directions = new HashSet<>();
		int found = 0;
		for (Element path : elements(document, SVG, "path")) {
			if (!path.getAttribute("class").contains("cross-schema")) {
				continue;
			}
			found++;
			assertEquals("url(#sqlapp-elk-manyAuto)", path.getAttribute("marker-end"));
			String[] names = relations.get(path.getAttribute("data-constraint"));
			assertNotNull(names);
			double[] referenced = bounds.get(names[0]);
			double[] referencing = bounds.get(names[1]);
			double[] p = points(path.getAttribute("d"));
			assertEquals(8, p.length);
			// Starts on a vertical border of the referenced table and leaves it.
			boolean leavesRight = Math.abs(p[0] - referenced[1]) < 0.001;
			assertTrue(leavesRight || Math.abs(p[0] - referenced[0]) < 0.001);
			assertTrue(leavesRight ? p[2] > p[0] : p[2] < p[0]);
			// Ends outside the referencing table with a last run that points at it.
			boolean entersLeft = p[6] <= referencing[0];
			assertTrue(entersLeft || p[6] >= referencing[1]);
			assertTrue(entersLeft ? p[4] < p[6] : p[4] > p[6]);
			directions.add(entersLeft);
		}
		assertEquals(2, found);
		assertEquals(2, directions.size(), "expected relations entering from both sides");
	}

	@Test
	void selfReferencesAreDrawnOutsideTheTable() throws Exception {
		Table employee = table("EMPLOYEE", "ID", "NAME", "MANAGER_ID");
		employee.getConstraints().addForeignKeyConstraint("FK_EMPLOYEE_MANAGER",
				employee.getColumns().get("MANAGER_ID"), employee.getColumns().get("ID"));
		String image = new TableSvgCreator(SVGDrawMode.NORMAL).generateSvg(List.of(employee)).getImage();
		write("self-reference.svg", image);
		assertFalse(image.contains("NaN"));
		assertFalse(image.contains("Infinity"));
		Document document = parse(image);
		double[] table = tableBounds(document).get("EMPLOYEE");
		List<Element> relations = elements(document, SVG, "path").stream().filter(e -> e.hasAttribute("marker-start"))
				.toList();
		assertEquals(1, relations.size());
		double[] p = points(relations.get(0).getAttribute("d"));
		// Sample every segment and require it to stay out of the table interior.
		for (int i = 2; i + 1 < p.length; i += 2) {
			for (int step = 0; step <= 20; step++) {
				double x = p[i - 2] + (p[i] - p[i - 2]) * step / 20.0;
				double y = p[i - 1] + (p[i + 1] - p[i - 1]) * step / 20.0;
				boolean inside = x > table[0] + 1 && x < table[1] - 1 && y > table[2] + 1 && y < table[3] - 1;
				assertFalse(inside, "segment " + (i / 2) + " crosses the table at " + x + "," + y);
			}
		}
		assertTrue(document.getDocumentElement().getTextContent().contains("FK_EMPLOYEE_MANAGER"));
	}

	/**
	 * Writes the image for visual inspection; the content is environment dependent.
	 */
	private static void write(String name, String image) throws Exception {
		Path output = Path.of("./build/test-results/" + name);
		Files.createDirectories(output.getParent());
		Files.writeString(output, image, StandardCharsets.UTF_8);
	}

	private static String relationLine(String mermaid, String constraintName) {
		return mermaid.lines().filter(line -> line.contains("\"" + constraintName + "\"")).findFirst().orElseThrow();
	}

	/**
	 * Absolute {left, right, top, bottom} of every table, keyed by its header text.
	 */
	private static Map<String, double[]> tableBounds(Document document) {
		Map<String, double[]> result = new HashMap<>();
		for (Element fo : elements(document, SVG, "foreignObject")) {
			double x = 0;
			double y = 0;
			for (Node n = fo.getParentNode(); n instanceof Element e; n = n.getParentNode()) {
				Matcher m = Pattern.compile("translate\\(\\s*([-0-9.]+)\\s*,\\s*([-0-9.]+)\\s*\\)")
						.matcher(e.getAttribute("transform"));
				if (m.find()) {
					x += Double.parseDouble(m.group(1));
					y += Double.parseDouble(m.group(2));
				}
			}
			Element header = null;
			for (Element div : elements(fo, XHTML, "div")) {
				if ("table-th".equals(div.getAttribute("class"))) {
					header = div;
					break;
				}
			}
			assertNotNull(header);
			result.put(header.getTextContent().trim(),
					new double[] { x, x + number(fo, "width"), y, y + number(fo, "height") });
		}
		return result;
	}

	private static double[] points(String d) {
		Matcher m = Pattern.compile("-?[0-9]+(?:\\.[0-9]+)?").matcher(d);
		List<Double> values = new ArrayList<>();
		while (m.find()) {
			values.add(Double.parseDouble(m.group()));
		}
		return values.stream().mapToDouble(Double::doubleValue).toArray();
	}

	private static Table table(String name, String... columns) {
		Table table = new Table(name);
		for (String column : columns) {
			table.getColumns().add(new Column(column).setDataType(DataType.BIGINT));
		}
		table.getColumns().get(columns[0]).setNotNull(true);
		table.setPrimaryKey("PK_" + name, table.getColumns().get(columns[0]));
		return table;
	}

	private static Document parse(String svg) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setNamespaceAware(true);
		return factory.newDocumentBuilder().parse(new InputSource(new StringReader(svg)));
	}

	private static List<Element> elements(Document document, String namespace, String name) {
		return toList(document.getElementsByTagNameNS(namespace, name));
	}

	private static List<Element> elements(Element element, String namespace, String name) {
		return toList(element.getElementsByTagNameNS(namespace, name));
	}

	private static Element first(Document document, String namespace, String name) {
		return elements(document, namespace, name).get(0);
	}

	private static List<Element> toList(NodeList nodes) {
		List<Element> result = new ArrayList<>();
		for (int i = 0; i < nodes.getLength(); i++) {
			result.add((Element) nodes.item(i));
		}
		return result;
	}

	private static List<Element> children(Element element, String localName) {
		List<Element> result = new ArrayList<>();
		for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (n instanceof Element e && localName.equals(e.getLocalName())) {
				result.add(e);
			}
		}
		return result;
	}

	private static Element previousElement(Element element) {
		for (Node n = element.getPreviousSibling(); n != null; n = n.getPreviousSibling()) {
			if (n instanceof Element e) {
				return e;
			}
		}
		throw new AssertionError("no previous element");
	}

	private static double number(Element element, String attribute) {
		return Double.parseDouble(element.getAttribute(attribute));
	}
}
