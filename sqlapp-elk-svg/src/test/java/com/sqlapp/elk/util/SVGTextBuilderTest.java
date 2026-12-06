/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-virtica.
 *
 * sqlapp-core-virtica is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-virtica is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-virtica.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.elk.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SVGTextBuilderTest {

	@Test
	void test() {
		String text = "FK_NAME\nCASCADE=(UPD,DEL)\nVIRTUAL";
		String[] args = text.split("\n");
		SVGTextBuilder builder = new SVGTextBuilder(args);
		assertEquals(122.0, builder.getMaxLength());
		assertEquals(3, builder.getCount());
		assertEquals(text, builder.getText());
		// Every following line restarts at the same x with a constant advance.
		String expect = "FK_NAME<tspan x='5.500000' dy='1.2em'>CASCADE=(UPD,DEL)</tspan>"
				+ "<tspan x='5.500000' dy='1.2em'>VIRTUAL</tspan>";
		assertEquals(expect, builder.toSvgText(5.5));
	}

	@Test
	void skipsEmptyLinesAndEscapesText() {
		SVGTextBuilder builder = new SVGTextBuilder(new String[] { "", "A<B", null, "C&D" });
		assertEquals(2, builder.getCount());
		assertEquals("A<B\nC&D", builder.getText());
		assertEquals("A&lt;B<tspan x='0.000000' dy='1.2em'>C&amp;D</tspan>", builder.toSvgText(0));
	}

}
