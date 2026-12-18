-- Fictional tables of the Transform example. Run once on a disposable PostgreSQL
-- database; it drops and recreates the transform_demo schema.
DROP SCHEMA IF EXISTS transform_demo CASCADE;
CREATE SCHEMA transform_demo;

-- Flat order lines as a legacy system exported them; status C marks a cancelled line.
CREATE TABLE transform_demo.legacy_order_lines (
    order_no integer NOT NULL,
    line_no integer NOT NULL,
    item varchar(40) NOT NULL,
    quantity integer NOT NULL,
    unit_price numeric(10, 2) NOT NULL,
    status char(1) NOT NULL,
    PRIMARY KEY (order_no, line_no)
);
INSERT INTO transform_demo.legacy_order_lines VALUES
    (1001, 1, 'Pencil', 10, 1.20, 'A'),
    (1001, 2, 'Notebook', 3, 4.50, 'A'),
    (1001, 3, 'Eraser', 5, 0.80, 'C'),
    (1002, 1, 'Stapler', 1, 12.00, 'A'),
    (1003, 1, 'Paper', 2, 6.00, 'C');

-- Written by the BuildOrders tree step. The foreign key defines the tree.
CREATE TABLE transform_demo.orders (
    order_no integer PRIMARY KEY,
    line_count integer NOT NULL,
    subtotal numeric(12, 2) NOT NULL,
    tax numeric(12, 2) NOT NULL
);
CREATE TABLE transform_demo.order_lines (
    order_no integer NOT NULL REFERENCES transform_demo.orders (order_no),
    line_no integer NOT NULL,
    item varchar(40) NOT NULL,
    quantity integer NOT NULL,
    amount numeric(12, 2) NOT NULL,
    PRIMARY KEY (order_no, line_no)
);
