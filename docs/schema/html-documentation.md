# HTML database documentation

[Documentation index](../README.md) · [Section index](README.md)

sqlapp generates a browsable HTML reference from a saved Schema XML file or an
in-memory `Catalog`. The generated site is a static directory: it needs no
database connection or application server and can be archived, published by a
static-site host, or reviewed as a build artifact.

Schema XML is the canonical machine-readable snapshot. HTML, SVG, Mermaid and
DDL are derived views of the same Schema model.

## What the generated site contains

The site includes an overview and navigation for every object type present in
the input. Depending on the database and captured metadata, this can include:

- schemas, tables, columns, indexes and relationships;
- views, materialized views and logs, external tables and table links;
- physical projections, their output/sort columns, SELECT/DDL and source-table links;
- functions, procedures, packages, triggers, rules and events;
- sequences, synonyms, database links, domains and user-defined types;
- tablespaces, partition functions and partition schemes;
- XML schemas, assemblies, operators, operator classes and dimensions;
- users, roles, privileges and database settings.

Empty database-specific sections are omitted. Object lists support browser-side
search, sorting and column filtering where the generated table enables them.
Physical and logical names and remarks are shown when they are present in the
Schema model or supplied dictionary files.

## Table details

Detail headers group the object type and title together, with the physical name
below when a display name exists. Schema and owner information appear alongside
the title on wide screens and wrap below it on narrow screens.

Each table has a detail page. Its **Base** tab contains the table and column
definition together with available keys, constraints, indexes, statements and
database-specific metadata. Additional tabs appear only when their data exists,
including rows captured in Schema XML, tablespace information, partitioning,
temporal definitions, vector metadata, statistics and specifics.

The **DDL** tab always shows the table's `CREATE` DDL. sqlapp selects the dialect
from catalog product metadata. If the XML does not contain product metadata, the
default dialect is used. The DDL is generated from the same table model and is
escaped before insertion into HTML.

The **Relationships** tab shows an ER diagram centered on the current table.
The current table uses the detailed display; related tables use the compact
display. The diagram includes foreign-key parents and children, inheritance
parents and children, partition ancestors and immediate partitions. Tables
without relationships still show their own definition. Physical names are always
available, with a logical-name variant when display names exist. Each diagram
also has a Mermaid download. Catalog and viewpoint diagrams remain available on
the relationship page.

If Schema XML contains table rows, those values can appear in the generated
site. Treat documentation generated from row-bearing XML according to the same
data-handling rules as its source file.

## ER diagrams and navigation

The relationship page contains SVG diagrams for the catalog and configured
viewpoints. Schema detail pages can also contain their schema-level diagrams.
The catalog diagram offers **Compact** and **Full** tabs even when no foreign
keys exist. Compact shows primary-key and foreign-key columns plus columns with
an ordinal below 5; Full shows all columns. Logical-name variants are available
when table or column display names exist.

Click a table heading in an embedded SVG to open that table's detail page. The
diagrams include modeled foreign keys and can also include logical foreign keys
loaded from `foreignKeyDefinitionDirectory`. Inheritance and partition-parent
relationships are rendered when both endpoint tables are selected.

Every displayed SVG has a corresponding UTF-8 Mermaid source file in the
`diagrams/` directory and a **Mermaid (.mmd)** download link. Mermaid output is
intended for exchange, editing and rendering by other tools; the embedded SVG
provides navigation inside the generated HTML site.

## Viewpoints and dictionaries

A viewpoint is a named selection of Schema tables. Supply `viewpointsFile` to
add one tab per viewpoint to the relationship page, or also set `viewpointId`
to generate documentation for one selected table set. The underlying Schema XML
is not changed. See [Schema viewpoints](viewpoints.md) for the YAML format
and name-resolution rules.

Dictionary files can add or override logical names and remarks used by the
documentation. Logical foreign-key definitions can describe relationships that
are known by the application but are not declared as database constraints.

## Generate with Gradle

```groovy
tasks.named('generateHtmlDocs') {
    targetFile = layout.projectDirectory.file('schemas/Catalog.xml')
    outputDirectory = layout.buildDirectory.dir('docs/database')

    // Optional inputs
    dictionaryFileDirectory = layout.projectDirectory.dir('dictionaries')
    foreignKeyDefinitionDirectory = layout.projectDirectory.dir('foreign-keys')
    viewpointsFile = layout.projectDirectory.file('viewpoints.yaml')
}
```

Run:

```text
./gradlew generateHtmlDocs
```

Open `index.html` in the configured output directory. The minimum configuration
needs only `targetFile` and `outputDirectory`; all enrichment inputs are
optional. Generation reads the saved XML and does not connect to the database.

See [Schema XML, SQL, and HTML tasks](../gradle-plugin/schema-sql-and-html.md) for
the full Gradle property table and [Command API getting started](../getting-started/command-api.md#generate-html-without-a-database-connection)
for direct Java use.

## Generated files

The output directory is a self-contained static site. Its main artifacts are:

| Path | Contents |
|---|---|
| `index.html` | Catalog overview and site entry point |
| `relationships.html` | Catalog and viewpoint ER diagrams |
| `tables.html`, `columns.html`, `indexes.html` | Cross-schema object lists |
| `tables/*.html` | Table detail and DDL pages |
| `schemas/*.html` | Schema details and schema ER diagrams |
| `diagrams/*.svg` | Embedded, clickable ER diagrams |
| `diagrams/*.mmd` | Downloadable Mermaid ER sources |
| Other plural directories and HTML files | Lists and details for object types present in the Schema model |

Keep the directory structure intact when publishing or archiving the output,
because pages, styles, scripts and diagrams use relative links.

## Scope and limitations

On diagrams with multiple modes, choose **Names: Physical / Logical** and
**Columns: Compact / Detailed** independently. Unavailable choices are disabled;
the existing Compact, LogicalCompact, Full and LogicalFull URL fragments still
open their corresponding modes. **Legend and display modes** explains column
icons, line endpoints, solid/dashed relationships and exactly what Compact omits.

All generated controls work without CDN access: tabs, diagrams, table search,
column visibility, sorting and syntax highlighting. Tabs support arrow keys,
Home/End and Enter/Space, and nested diagram links reveal their parent tabs.
Column checkboxes preserve the configured initial visibility. Sort a column by
clicking its heading button or using Enter/Space; click again to reverse order.
Numeric columns compare decimal values without rounding large integers; other
columns use natural text order. Empty values remain last. Tables marked
`data-sortable="false"` or containing spanning body cells retain their row order.

Prism and highlight.js are bundled, with their original versions and licenses,
under `assets/`. Generation and browsing do not download dependencies. Each page
links to `assets/NOTICE.txt`; full license texts and `assets/SOURCES.sha256` record
redistribution terms, source URLs and checksums. Distribute the entire output
directory, including these notices and assets, when sharing the documentation.

Relationship diagrams on catalog, viewpoint, schema and table pages open fitted
to a scrollable viewport. Use **Fit to view**, **100%**, or the **− / +** buttons
to change scale; at larger scales, scroll to inspect the diagram. Fitted diagrams
adjust when the window or active tab changes. The toolbar also opens the original
SVG in a new tab or downloads it; Mermaid downloads remain available separately.
These controls work with local `file://` pages without an additional library.

**Drag to pan** is enabled by default. Move the diagram by dragging with the primary pointer
button, including over tables inside the diagram. Disable it again or press
Escape to restore normal text selection. A click without dragging still follows
table links; completing a drag does not open a link. Scrollbars remain available.

Search by physical or logical table name (including catalog/schema names), then
choose a result or press Enter to move to the first match at 100% scale. Selection
highlights the table, its direct neighbors and connecting relationships; unrelated
objects fade. **Clear selection** restores the full diagram. Embedded table links
open their detail pages in the same browser tab, rather than inside the diagram.
Browser Back returns to the ER page and restores its scale, position, search,
selection and drag mode from that history entry. The active diagram mode remains
in the URL fragment. Search and selection apply independently to each diagram.
The generated HTML embeds the SVG for local interaction, increasing page size;
the original SVG and Mermaid files remain separate download artifacts.

- The generated HTML is a read-only representation; edit Schema XML, dictionary,
  logical-relation or viewpoint inputs and regenerate it to make changes.
- Mermaid preserves schema relationships and identifiers but does not reproduce
  SVG layout or styling exactly.
- A partition that is only opaque vendor metadata and is not a Schema table is
  not synthesized as an ER entity.
- The site documents only metadata and rows present in its input snapshot.

