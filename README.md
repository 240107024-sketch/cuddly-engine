# Inventory Activity Analyzer

A Java 21 web application for importing a shop's product catalog and order activity, filtering by SKU and zone, and comparing two date ranges. The browser interface is in English. The server, database integration and range algorithms are written in Java. The front end uses HTML, CSS and plain JavaScript.

## Run locally

1. Install **JDK 21 or newer**. On Windows, open Command Prompt in the extracted project folder and check `java -version` and `javac -version`.
2. Run `run.bat` on Windows or `./run.sh` on Linux/macOS.
3. Open **http://127.0.0.1:8080** with the bundled sample already loaded. The included `inventory.db` holds 24 products and 34,434 real UCI records. If you start without that file, SQLite creates a fresh database and **Load UCI sample** seeds it. No database server or Maven installation is needed.

If port 8080 is occupied, set `INVENTORY_PORT` before running. Stop the server with Ctrl+C.
The downloadable ZIP bundles JDBC drivers. For a source checkout, create lib/ and download the JDBC drivers below.
The server binds to localhost and assumes one application instance per database. Deploying it to a shared network would require a deployment design with authentication and coordinated database writes.

## Use PostgreSQL

Create an empty database named `inventory` and use a PostgreSQL account permitted to create tables in that database. Example for Windows Command Prompt:

```bat
set "INVENTORY_DB_URL=jdbc:postgresql://127.0.0.1:5432/inventory"
set "INVENTORY_DB_USER=inventory_user"
set "INVENTORY_DB_PASSWORD=your_password"
run.bat
```

On Linux/macOS, use `export INVENTORY_DB_URL=...`, `export INVENTORY_DB_USER=...` and `export INVENTORY_DB_PASSWORD=...` before `./run.sh`. Tables are created automatically. Both database engines accept the same two CSVs. To transfer a starter dataset to another engine, switch the connection and import the same files there. SQLite and PostgreSQL have independent storage.

## Import another shop's data

Use **Data imports**. Download the templates from the interface. The CSVs must be UTF-8 and comma-separated. Column order can vary. Extra fields are ignored, but remove personal data from files before import. Dates are inclusive and use YYYY-MM-DD in 2000–2099.

1. Catalog columns are `sku,name`. Import the product catalog first.
2. Activity columns are `id,date,sku,zone,type,quantity,purchase_id`. Use stable unique line IDs, a positive integer quantity and the same zone spelling throughout. Zone can be a city, warehouse or delivery region depending on your data. For an Ozon export, map the relevant fields to these columns before importing. A direct Ozon API connection or automatic conversion of seller reports is outside this version.

| Activity type | Meaning | Date used in range queries |
|---|---|---|
| PURCHASE | Units confirmed as collected or bought | Purchase date |
| RETURN | Units returned from a specific purchase | Original purchase date |
| CANCELLATION | Cancelled units recorded separately | Cancellation date |
| NOT_COLLECTED | Units recorded as uncollected | Event date |
| INVOICE | Public invoice proxy without verified fulfillment/return coverage | Invoice date |

A RETURN must reference the ID of an imported PURCHASE in `purchase_id`, with the same SKU and zone. The date must be on or after the purchase, and total returns cannot exceed purchased units. Keep `purchase_id` empty for other event types. Purchases in the same file are processed before returns. Valid rows are persisted individually, identical rows are skipped, and row errors are shown after import. Use **Edit** in the operation table to correct a quantity. Imported events are visible after restarting the Java server.

**Verified return rate** divides linked returned units by confirmed purchased units in the selected purchase period. No confirmed purchases means a dash. A posted return can revise an earlier purchase period. A missing linked return in the incoming export will affect the observed rate, so use complete coverage when comparing periods. **Purchased units** includes INVOICE units as a proxy where present. **Net units sold** subtracts linked returns from purchased units. Cancellations are reported separately.

## Defense walkthrough

1. Load the bundled real UCI sample. Select **United Kingdom**, keep **All products**, compare **November 1–30, 2011** against **October 1–31, 2011**. You should see 59,407 invoiced units in November and 34,875 in October if the sample has been imported without edits. Use the **Experiments** tab to run both range methods on the real sample.
2. To demonstrate the linked percentage separately, import the two files under `data/verification`. These are a **synthetic feature-check fixture** and are excluded from the measured real-data experiments in the report. Select SKU `CHECK-001` and zone **Almaty**, then compare June 2026 against May 2026. June shows **40 purchased, 5 returned, 12.5%, and 35 net**. The return was posted in July but belongs to June's purchase. Correct the return from 5 to 6 in Recent operations and the current rate becomes 15%.
3. Explain `src/RangeIndex.java`. The range total is prefix(end + 1) minus prefix(start). For an update, `i += i & -i` jumps to the next Fenwick node covering the date. Prefix sums answer in constant time but update all following entries. Open the report for the measured values and their limitations.

## Files and reproducibility

- `src/Main.java` starts the server and routes API requests.
- `src/Store.java` implements JDBC storage, import rules, period filters and active range indexes.
- `src/RangeIndex.java` contains both algorithms. `src/Benchmark.java` compares them on the same replay and checks every query with direct summation.
- `web/` contains the dashboard. `data/` holds the real sample, CSV headers and feature-check fixture.
- The complete downloadable ZIP includes the three-page technical report. `report/benchmark-results.json` records measured runs.
- `tools/prepare_uci.py` regenerates the sample from the original UCI workbook with Python and openpyxl.
- `python tools/verify.py results.json` runs the SQLite integration checks. Optionally pass a second argument with a disposable, empty PostgreSQL JDBC URL and set `INVENTORY_DB_USER` and `INVENTORY_DB_PASSWORD` for the test. Use a new PostgreSQL database for each run.

Data source: Daqing Chen, *Online Retail*, UCI Machine Learning Repository, DOI 10.24432/C5BW33, CC BY 4.0. [Source and original download](https://archive.ics.uci.edu/dataset/352/online+retail).

## GitHub and hosted demo

For a source checkout, download [SQLite JDBC](https://repo.maven.apache.org/maven2/org/xerial/sqlite-jdbc/3.50.3.0/sqlite-jdbc-3.50.3.0.jar) to `lib/sqlite.jar`. If using PostgreSQL locally, download [PostgreSQL JDBC](https://repo.maven.apache.org/maven2/org/postgresql/postgresql/42.7.8/postgresql-42.7.8.jar) to `lib/postgresql.jar`. Extract `data/uci-activity.csv.gz` to `data/uci-activity.csv` (Docker and CI do this automatically). Use **Load UCI sample** once to initialize the local SQLite database.

Connect this GitHub repository from the Render Blueprint dashboard. GitHub Actions verifies the Java app and builds the Docker image on changes. The Render Blueprint deploys from the linked branch after CI passes. The public dashboard automatically loads the bundled sample and supports product filters, zone filters and period comparison. Imports, corrections and performance experiments are available in the local app.
