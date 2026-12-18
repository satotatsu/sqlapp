package transform;

import com.sqlapp.data.schemas.migration.MigrationTreeStep;
import com.sqlapp.jdbc.sql.JdbcTreeDataSession;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Tree step of the Transform example: turns flat legacy order lines into
 * orders and their lines. sqlapp passes a JdbcTreeDataSession over the written
 * tables; the rows are written parent first in batches inside the run
 * transaction. The class is compiled from the transform source set and loaded
 * through stepClasspath.
 */
public class BuildOrders implements MigrationTreeStep.Work {

    private record Line(int orderNo, int lineNo, String item, int quantity, BigDecimal amount) {}

    @Override
    public void run(JdbcTreeDataSession session, MigrationTreeStep.Context context)
            throws SQLException {
        var orders = context.table("orders");
        var orderLines = context.table("order_lines");
        var taxRate = new BigDecimal(context.parameters().get("taxRate").toString());
        var lines = new ArrayList<Line>();
        try (var statement = context.connection().createStatement();
                var rows =
                        statement.executeQuery(
                                "SELECT order_no, line_no, item, quantity, unit_price FROM "
                                        + context.relation("active_lines")
                                        + " ORDER BY order_no, line_no")) {
            while (rows.next()) {
                int orderNo = rows.getInt(1);
                if (!lines.isEmpty() && lines.getFirst().orderNo() != orderNo) {
                    writeOrder(session, orders, orderLines, lines, taxRate);
                    lines.clear();
                }
                int quantity = rows.getInt(4);
                lines.add(
                        new Line(
                                orderNo,
                                rows.getInt(2),
                                rows.getString(3),
                                quantity,
                                rows.getBigDecimal(5).multiply(BigDecimal.valueOf(quantity))));
            }
        }
        if (!lines.isEmpty()) {
            writeOrder(session, orders, orderLines, lines, taxRate);
        }
    }

    private static void writeOrder(
            JdbcTreeDataSession session,
            com.sqlapp.data.schemas.Table orders,
            com.sqlapp.data.schemas.Table orderLines,
            List<Line> lines,
            BigDecimal taxRate)
            throws SQLException {
        var subtotal = lines.stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        var order = session.newRow(orders);
        order.put("order_no", lines.getFirst().orderNo());
        order.put("line_count", lines.size());
        order.put("subtotal", subtotal);
        order.put("tax", subtotal.multiply(taxRate).setScale(2, RoundingMode.HALF_UP));
        order.insert();
        for (var line : lines) {
            var row = session.newRow(orderLines);
            row.put("order_no", line.orderNo());
            row.put("line_no", line.lineNo());
            row.put("item", line.item());
            row.put("quantity", line.quantity());
            row.put("amount", line.amount());
            row.insert();
        }
    }
}
