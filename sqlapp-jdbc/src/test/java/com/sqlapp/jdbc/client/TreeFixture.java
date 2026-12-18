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

import java.util.ArrayList;
import java.util.List;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * orders -> order_detail -> detail_note (identity keys) and invoice ->
 * invoice_line (explicit, composite keys), created from the Schema model.
 */
final class TreeFixture {

	private TreeFixture() {
	}

	private static Column identity(final String name) {
		final Column column = new Column(name).setDataType(DataType.BIGINT).setNotNull(true);
		column.setIdentity(true);
		return column;
	}

	static Catalog catalog() {
		final Table orders = new Table("orders");
		orders.getColumns().add(identity("order_id"));
		orders.getColumns().add(new Column("customer").setDataType(DataType.VARCHAR).setLength(20));
		orders.getColumns().add(new Column("status").setDataType(DataType.VARCHAR).setLength(10));
		orders.setPrimaryKey("pk_orders", orders.getColumns().get("order_id"));

		final Table detail = new Table("order_detail");
		detail.getColumns().add(identity("detail_id"));
		detail.getColumns().add(new Column("order_id").setDataType(DataType.BIGINT).setNotNull(true));
		detail.getColumns().add(new Column("product").setDataType(DataType.VARCHAR).setLength(20));
		detail.getColumns().add(new Column("qty").setDataType(DataType.INT));
		detail.setPrimaryKey("pk_order_detail", detail.getColumns().get("detail_id"));

		final Table note = new Table("detail_note");
		note.getColumns().add(identity("note_id"));
		note.getColumns().add(new Column("detail_id").setDataType(DataType.BIGINT).setNotNull(true));
		note.getColumns().add(new Column("text").setDataType(DataType.VARCHAR).setLength(40));
		note.setPrimaryKey("pk_detail_note", note.getColumns().get("note_id"));

		final Table invoice = new Table("invoice");
		invoice.getColumns().add(new Column("invoice_no").setDataType(DataType.INT).setNotNull(true));
		invoice.getColumns().add(new Column("title").setDataType(DataType.VARCHAR).setLength(20));
		invoice.setPrimaryKey("pk_invoice", invoice.getColumns().get("invoice_no"));

		final Table line = new Table("invoice_line");
		line.getColumns().add(new Column("invoice_no").setDataType(DataType.INT).setNotNull(true));
		line.getColumns().add(new Column("line_no").setDataType(DataType.INT).setNotNull(true));
		line.getColumns().add(new Column("item").setDataType(DataType.VARCHAR).setLength(20));
		line.setPrimaryKey("pk_invoice_line", line.getColumns().get("invoice_no"), line.getColumns().get("line_no"));

		final Catalog catalog = new Catalog();
		final Schema schema = new Schema();
		for (final Table table : List.of(orders, detail, note, invoice, line)) {
			schema.getTables().add(table);
		}
		catalog.getSchemas().add(schema);
		detail.getConstraints().addForeignKeyConstraint("fk_detail_order", detail.getColumns().get("order_id"),
				orders.getColumns().get("order_id"));
		note.getConstraints().addForeignKeyConstraint("fk_note_detail", note.getColumns().get("detail_id"),
				detail.getColumns().get("detail_id"));
		line.getConstraints().addForeignKeyConstraint("fk_line_invoice", line.getColumns().get("invoice_no"),
				invoice.getColumns().get("invoice_no"));
		return catalog;
	}

	@DbTable("orders")
	public static class Order {
		private Long orderId;
		private String customer;
		private String status;
		@DbChildren
		private List<OrderDetail> details = new ArrayList<>();

		public Order() {
		}

		public Order(final String customer, final OrderDetail... details) {
			this.customer = customer;
			this.details.addAll(List.of(details));
		}

		public Long getOrderId() {
			return orderId;
		}

		public void setOrderId(final Long orderId) {
			this.orderId = orderId;
		}

		public String getCustomer() {
			return customer;
		}

		public void setCustomer(final String customer) {
			this.customer = customer;
		}

		public String getStatus() {
			return status;
		}

		public void setStatus(final String status) {
			this.status = status;
		}

		public List<OrderDetail> getDetails() {
			return details;
		}

		public void setDetails(final List<OrderDetail> details) {
			this.details = details;
		}
	}

	public static class OrderDetail {
		private Long detailId;
		private Long orderId;
		private String product;
		private Integer qty;
		@DbChildren
		private List<DetailNote> notes;

		public OrderDetail() {
		}

		public OrderDetail(final String product, final Integer qty, final DetailNote... notes) {
			this.product = product;
			this.qty = qty;
			this.notes = notes.length == 0 ? null : new ArrayList<>(List.of(notes));
		}

		public Long getDetailId() {
			return detailId;
		}

		public void setDetailId(final Long detailId) {
			this.detailId = detailId;
		}

		public Long getOrderId() {
			return orderId;
		}

		public void setOrderId(final Long orderId) {
			this.orderId = orderId;
		}

		public String getProduct() {
			return product;
		}

		public void setProduct(final String product) {
			this.product = product;
		}

		public Integer getQty() {
			return qty;
		}

		public void setQty(final Integer qty) {
			this.qty = qty;
		}

		public List<DetailNote> getNotes() {
			return notes;
		}
	}

	public static class DetailNote {
		public Long noteId;
		public Long detailId;
		public String text;

		public DetailNote() {
		}

		public DetailNote(final String text) {
			this.text = text;
		}
	}

	public record Invoice(int invoiceNo, String title, @DbChildren List<InvoiceLine> lines) {
	}

	public record InvoiceLine(Integer invoiceNo, int lineNo, String item) {
	}
}
