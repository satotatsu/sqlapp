/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.text.ParseException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sqlapp.AbstractTest;

/**
 * Json用のユーティリティのテストケース
 * 
 * 
 */
public class TomlConverterTest extends AbstractTest {

	private final TomlConverter tomlConverter = new TomlConverter();
	private final JsonConverter jsonConverter = new JsonConverter();

	/**
	 * YAMLのテストを行います
	 * 
	 * @throws ParseException
	 */
	@Test
	public void testToToml() throws ParseException {
		final Object obj = jsonConverter
				.fromJsonString(FileUtils.getInputStream(new File("src/test/resources/test.json")), Object.class);
		final Map<String, Object> root = Map.of("items", obj);
		final String text = tomlConverter.toJsonString(root);
		assertEquals(root, tomlConverter.fromJsonString(text, Map.class));
	}

	@Test
	public void testToToml2() throws ParseException {
		final Map<String, Object> map = CommonUtils.linkedMap();
		map.put("id", 1);
		map.put("name", "name1");
		final String text = tomlConverter.toJsonString(map);
		assertEquals(map, tomlConverter.fromJsonString(text, Map.class));
	}

	@Test
	public void testToToml3() throws ParseException {
		List<Object> list = CommonUtils.list();
		Map<String, Object> map = CommonUtils.linkedMap();
		map.put("id", 1);
		map.put("name", "name1");
		list.add(map);
		map = CommonUtils.linkedMap();
		map.put("id", 2);
		map.put("name", "name2");
		list.add(map);
		Map<String, Object> root = CommonUtils.linkedMap();
		root.put("items", list);
		// tomlConverter.setIndentOutput(true);
		final String text = tomlConverter.toJsonString(root);
		assertEquals(root, tomlConverter.fromJsonString(text, Map.class));
	}

	@Test
	void rejectsRootArraysInsteadOfWritingInvalidToml() {
		final RuntimeException exception = assertThrows(RuntimeException.class,
				() -> tomlConverter.toJsonString(List.of(Map.of("id", 1))));
		assertInstanceOf(tools.jackson.dataformat.toml.TomlStreamWriteException.class, exception.getCause());
	}

}
