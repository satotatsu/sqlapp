/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.sqlserver.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import com.sqlapp.core.test.AbstractTest;
import com.sqlapp.data.schemas.IndexType;

public class SqlServerUtilsTest extends AbstractTest {

	@Test
	public void testGetIndexTypeForColumnStoreIndexes() {
		assertEquals(IndexType.ClusteredColumnStore, SqlServerUtils.getIndexType(5));
		assertEquals(IndexType.NonClusteredColumnStore, SqlServerUtils.getIndexType(6));
		assertEquals(IndexType.Json, SqlServerUtils.getIndexType(9));
	}

	@Test
	public void testGetTriggerStatement() {
		assertEquals("INSERT INTO dbo.audit SELECT id FROM inserted",
				SqlServerUtils.getTriggerStatement("CREATE TRIGGER dbo.trg_ascii ON dbo.items AFTER INSERT AS"
						+ " INSERT INTO dbo.audit SELECT id FROM inserted"));
		// CREATE in the body does not move the start.
		assertEquals("BEGIN CREATE TABLE #t (id int); END", SqlServerUtils.getTriggerStatement(
				"CREATE TRIGGER t ON dbo.items AFTER INSERT AS BEGIN CREATE TABLE #t (id int); END"));
	}

	/**
	 * プロシージャのステートメント部分抜き出しテスト1
	 */
	@Test
	public void testGetProcedureStatement1() {
		String input = getResource("create_procedure1.sql");
		String expected = getResource("create_procedure_statement1.sql");
		assertEquals(expected, SqlServerUtils.getProcedureStatement(input));
	}

	/**
	 * プロシージャのステートメント部分抜き出しテスト2
	 */
	@Test
	public void testGetProcedureStatement2() {
		String input = getResource("create_procedure2.sql");
		String expected = getResource("create_procedure_statement2.sql");
		assertEquals(expected, SqlServerUtils.getProcedureStatement(input));
	}

	/**
	 * プロシージャのステートメント部分抜き出しテスト3
	 */
	@Test
	public void testGetProcedureStatement3() {
		String input = getResource("create_procedure3.sql");
		String expected = getResource("create_procedure_statement3.sql");
		assertEquals(expected, SqlServerUtils.getProcedureStatement(input));
	}

	/**
	 * 関数のステートメント部分抜き出しテスト1
	 */
	@Test
	public void testGetFunctionStatement1() {
		String input = getResource("create_function1.sql");
		String expected = getResource("create_function_statement1.sql");
		assertEquals(expected, SqlServerUtils.getFunctionStatement(input, "FN"));
	}

	/**
	 * 関数のステートメント部分抜き出しテスト2
	 */
	@Test
	public void testGetFunctionStatement2() {
		String input = getResource("create_function2.sql");
		String expected = getResource("create_function_statement2.sql");
		assertEquals(expected, SqlServerUtils.getFunctionStatement(input, "IF"));
	}

	/**
	 * 関数のステートメント部分抜き出しテスト3
	 */
	@Test
	public void testGetFunctionStatement3() {
		String input = getResource("create_function3.sql");
		String expected = getResource("create_function_statement3.sql");
		assertEquals(expected, SqlServerUtils.getFunctionStatement(input, "TF"));
	}

	/**
	 * 関数のステートメント部分抜き出しテスト3(リターン変数名)
	 */
	@Test
	public void testGetFunctionStatement3_return() {
		String input = getResource("create_function3.sql");
		assertEquals("@retFindReports", SqlServerUtils.getFunctionReturnName(input));
	}

	/**
	 * 関数のステートメント部分抜き出しテスト3(テーブル定義)
	 */
	@Test
	public void testGetFunctionStatement3_table() {
		String input = getResource("create_function3.sql");
		String expected = getResource("create_function_table3.sql");
		assertEquals(expected, SqlServerUtils.getFunctionReturnTable(input));
	}

	/**
	 * 関数のステートメント部分抜き出しテスト5(テーブル定義)
	 */
	@Test
	public void testGetFunctionStatement5_table() {
		String input = getResource("create_function5.sql");
		String expected = getResource("create_function_table5.sql");
		assertEquals(expected, SqlServerUtils.getFunctionReturnTable(input));
	}

	/**
	 * 名前置換
	 */
	@Test
	public void testReplaceNames() {
		assertEquals("(EndDate>=StartDate OR EndDate IS NULL)",
				SqlServerUtils.replaceNames("([EndDate]>=[StartDate] OR [EndDate] IS NULL)"));
	}

	@Test
	public void testReplaceNamesKeepsDelimitedNamesThatNeedBrackets() {
		assertEquals("[c)]>(0)", SqlServerUtils.replaceNames("[c)]>(0)"));
		assertEquals("[a-b]>(0)", SqlServerUtils.replaceNames("[a-b]>(0)"));
		assertEquals("[order]>(0) AND [Select] IS NULL",
				SqlServerUtils.replaceNames("[order]>(0) AND [Select] IS NULL"));
		assertEquals("[1st]>(0)", SqlServerUtils.replaceNames("[1st]>(0)"));
		assertEquals("[#t]>(0) AND [@v]>(0)", SqlServerUtils.replaceNames("[#t]>(0) AND [@v]>(0)"));
		assertEquals("[a]]b]>(0)", SqlServerUtils.replaceNames("[a]]b]>(0)"));
		assertEquals("[my col]>(0)", SqlServerUtils.replaceNames("[my col]>(0)"));
	}

	@Test
	public void testReplaceNamesUnquotesRegularIdentifiers() {
		assertEquals("CONVERT(varchar(8),getdate(),(112))",
				SqlServerUtils.replaceNames("CONVERT([varchar](8),getdate(),(112))"));
		assertEquals("dbo.f(a_1$#@)", SqlServerUtils.replaceNames("[dbo].[f]([a_1$#@])"));
		assertEquals("\u5217\u540d>(0)", SqlServerUtils.replaceNames("[\u5217\u540d]>(0)"));
		assertEquals("_x>(0)", SqlServerUtils.replaceNames("[_x]>(0)"));
	}

	@Test
	public void testReplaceNamesIgnoresStringLiteralsAndQuotedIdentifiers() {
		assertEquals("a like '[abc]%'", SqlServerUtils.replaceNames("[a] like '[abc]%'"));
		assertEquals("a like N'[0-9]''[x]'", SqlServerUtils.replaceNames("[a] like N'[0-9]''[x]'"));
		assertEquals("\"[x]\">(0)", SqlServerUtils.replaceNames("\"[x]\">(0)"));
		assertEquals("[a", SqlServerUtils.replaceNames("[a"));
		assertEquals("a='[b", SqlServerUtils.replaceNames("[a]='[b"));
		assertNull(SqlServerUtils.replaceNames(null));
	}

	@Test
	public void testReplaceNamesForColumn() {
		assertEquals("A>(0) AND [B]>(0)", SqlServerUtils.replaceNames("[A]>(0) AND [B]>(0)", "A"));
		assertEquals("[order]>(0)", SqlServerUtils.replaceNames("[order]>(0)", "order"));
		assertEquals("[c)]>(0)", SqlServerUtils.replaceNames("[c)]>(0)", "c)"));
		assertEquals("A>(0) AND B>(0)", SqlServerUtils.replaceNames("[A]>(0) AND [B]>(0)", null));
	}

	@Test
	public void testUnwrapParenthesesSimple() {
		assertEquals("0", SqlServerUtils.unwrapParentheses("((0))"));
		assertEquals("getdate()", SqlServerUtils.unwrapParentheses("(getdate())"));
		assertEquals("N'abc'", SqlServerUtils.unwrapParentheses("(N'abc')"));
		assertEquals("", SqlServerUtils.unwrapParentheses("()"));
		assertEquals("getdate()", SqlServerUtils.unwrapParentheses("getdate()"));
		assertNull(SqlServerUtils.unwrapParentheses(null));
		assertEquals("", SqlServerUtils.unwrapParentheses(""));
	}

	@Test
	public void testUnwrapParenthesesKeepsUnenclosedExpressions() {
		assertEquals("(1)+(2)", SqlServerUtils.unwrapParentheses("((1)+(2))"));
		assertEquals("(1)+(2)", SqlServerUtils.unwrapParentheses("(1)+(2)"));
		assertEquals("([a])>(0)", SqlServerUtils.unwrapParentheses("(([a])>(0))"));
		assertEquals("[a]>(0) AND [b]<(10)", SqlServerUtils.unwrapParentheses("([a]>(0) AND [b]<(10))"));
		assertEquals("dateadd(day,(1),getdate())", SqlServerUtils.unwrapParentheses("(dateadd(day,(1),getdate()))"));
	}

	@Test
	public void testUnwrapParenthesesIgnoresQuotedText() {
		assertEquals("'a)'", SqlServerUtils.unwrapParentheses("('a)')"));
		assertEquals("'(a'", SqlServerUtils.unwrapParentheses("('(a')"));
		assertEquals("'it''s )'", SqlServerUtils.unwrapParentheses("('it''s )')"));
		assertEquals("('a')+(')')", SqlServerUtils.unwrapParentheses("(('a')+(')'))"));
		assertEquals("[c)]>(0)", SqlServerUtils.unwrapParentheses("([c)]>(0))"));
		assertEquals("[c]](]>(0)", SqlServerUtils.unwrapParentheses("([c]](]>(0))"));
		assertEquals("\"c)\">(0)", SqlServerUtils.unwrapParentheses("(\"c)\">(0))"));
	}

	@Test
	public void testUnwrapParenthesesKeepsUnbalancedInput() {
		assertEquals("((0)", SqlServerUtils.unwrapParentheses("((0)"));
		assertEquals("('a)", SqlServerUtils.unwrapParentheses("('a)"));
		assertEquals("([a)", SqlServerUtils.unwrapParentheses("([a)"));
	}
}
