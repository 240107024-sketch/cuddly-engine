import java.io.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;

final class Store implements AutoCloseable {
    static final LocalDate FIRST = LocalDate.of(2000, 1, 1);
    static final LocalDate LAST = LocalDate.of(2099, 12, 31);
    static final int DAYS = (int) (LAST.toEpochDay() - FIRST.toEpochDay() + 1);

    enum Kind { PURCHASE, RETURN, CANCELLATION, NOT_COLLECTED, INVOICE }

    record Product(String sku, String name) {}
    record Event(String id, LocalDate date, String sku, String zone, Kind kind,
                 int quantity, String purchaseId) {}
    record IndexedEvent(Event event, LocalDate attributedDate) {}
    record Summary(int added, int duplicates, List<String> errors, int invalid) {}
    record Totals(long purchases, long returned, long cancelled, long notCollected, long invoices) {
        long purchased() { return purchases + invoices; }

        Map<String, Object> fields() {
            var result = new LinkedHashMap<String, Object>();
            result.put("purchased", purchased());
            result.put("invoiced", invoices);
            result.put("returned", returned);
            result.put("net", purchased() - returned);
            result.put("cancelled", cancelled);
            result.put("notCollected", notCollected);
            result.put("returnRate", purchases == 0 ? null : 100.0 * returned / purchases);
            return result;
        }
    }

    private record Scope(String sku, String zone) {
        boolean includes(Event event) {
            return (sku.isEmpty() || sku.equals(event.sku()))
                    && (zone.isEmpty() || zone.equals(event.zone()));
        }
    }

    private static final class Series {
        final RangeIndex[] indexes = Arrays.stream(Kind.values())
                .map(kind -> new FenwickTree(DAYS)).toArray(RangeIndex[]::new);

        void add(IndexedEvent entry, int sign) {
            Event event = entry.event();
            indexes[event.kind().ordinal()].add(day(entry.attributedDate()), sign * (long) event.quantity());
        }

        Totals totals(LocalDate start, LocalDate end) {
            long[] values = new long[indexes.length];
            for (int i = 0; i < indexes.length; i++) {
                values[i] = indexes[i].sum(day(start), day(end));
            }
            return new Totals(values[0], values[1], values[2], values[3], values[4]);
        }
    }

    private final Connection db;
    private final Map<String, Product> products = new TreeMap<>();
    private final Map<String, IndexedEvent> events = new LinkedHashMap<>();
    private final Map<String, Long> returnedByPurchase = new HashMap<>();
    private final Map<Scope, Series> active = new LinkedHashMap<>(16, .75f, true);

    Store(String url, String user, String password) throws SQLException {
        db = user.isEmpty() ? DriverManager.getConnection(url)
                : DriverManager.getConnection(url, user, password);
        try (Statement statement = db.createStatement()) {
            if (url.startsWith("jdbc:sqlite:")) {
                statement.execute("PRAGMA foreign_keys = ON");
                statement.execute("PRAGMA journal_mode = WAL");
            }
            statement.execute("""
                CREATE TABLE IF NOT EXISTS products (
                    sku VARCHAR(120) PRIMARY KEY, name VARCHAR(240) NOT NULL
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS activity (
                    id VARCHAR(120) PRIMARY KEY, event_date VARCHAR(10) NOT NULL,
                    sku VARCHAR(120) NOT NULL REFERENCES products(sku), zone VARCHAR(120) NOT NULL,
                    kind VARCHAR(20) NOT NULL, quantity INTEGER NOT NULL CHECK (quantity > 0),
                    purchase_id VARCHAR(120) REFERENCES activity(id)
                )
                """);
            try (ResultSet rows = statement.executeQuery("SELECT sku, name FROM products")) {
                while (rows.next()) products.put(rows.getString(1),
                        new Product(rows.getString(1), rows.getString(2)));
            }
            var records = new ArrayList<Event>();
            try (ResultSet rows = statement.executeQuery("""
                    SELECT id,event_date,sku,zone,kind,quantity,purchase_id FROM activity
                    ORDER BY CASE WHEN kind='RETURN' THEN 1 ELSE 0 END, id
                    """)) {
                while (rows.next()) records.add(new Event(rows.getString(1), date(rows.getString(2)),
                        rows.getString(3), rows.getString(4), Kind.valueOf(rows.getString(5)),
                        rows.getInt(6), Objects.toString(rows.getString(7), "")));
            }
            for (Event event : records) remember(index(event));
        }
    }

    static LocalDate date(String value) {
        LocalDate date;
        try {
            date = LocalDate.parse(value);
        } catch (java.time.DateTimeException error) {
            throw new IllegalArgumentException("Use an ISO date (YYYY-MM-DD).");
        }
        if (date.isBefore(FIRST) || date.isAfter(LAST)) {
            throw new IllegalArgumentException("Dates must be in 2000–2099.");
        }
        return date;
    }

    static int day(LocalDate date) {
        return (int) (date.toEpochDay() - FIRST.toEpochDay());
    }

    private static String field(String value, String label, int max) {
        String cleaned = value.strip();
        if (cleaned.isEmpty() || cleaned.length() > max || cleaned.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid " + label + " (expected 1–" + max + " characters).");
        }
        return cleaned;
    }

    private IndexedEvent index(Event event) {
        if (event.kind() != Kind.RETURN) {
            if (!event.purchaseId().isEmpty()) {
                throw new IllegalArgumentException("Only a RETURN may include purchase_id.");
            }
            return new IndexedEvent(event, event.date());
        }
        IndexedEvent original = events.get(event.purchaseId());
        if (original == null || original.event().kind() != Kind.PURCHASE) {
            throw new IllegalArgumentException("RETURN requires the ID of an imported PURCHASE.");
        }
        Event purchase = original.event();
        if (!purchase.sku().equals(event.sku()) || !purchase.zone().equals(event.zone())
                || event.date().isBefore(purchase.date())) {
            throw new IllegalArgumentException("RETURN must match purchase SKU and zone and occur on or after purchase.");
        }
        long previous = returnedByPurchase.getOrDefault(purchase.id(), 0L);
        IndexedEvent old = events.get(event.id());
        if (old != null && old.event().kind() == Kind.RETURN
                && old.event().purchaseId().equals(purchase.id())) previous -= old.event().quantity();
        if (previous + event.quantity() > purchase.quantity()) {
            throw new IllegalArgumentException("Returned quantity would exceed the purchase.");
        }
        return new IndexedEvent(event, purchase.date());
    }

    private void apply(IndexedEvent entry, int sign) {
        Event event = entry.event();
        if (event.kind() == Kind.RETURN) {
            returnedByPurchase.merge(event.purchaseId(), sign * (long) event.quantity(), Long::sum);
        }
        active.forEach((scope, series) -> {
            if (scope.includes(event)) series.add(entry, sign);
        });
    }

    private void remember(IndexedEvent entry) {
        IndexedEvent old = events.put(entry.event().id(), entry);
        if (old != null) apply(old, -1);
        apply(entry, 1);
    }

    private boolean insert(Product product) throws SQLException {
        Product existing = products.get(product.sku());
        if (product.equals(existing)) return false;
        if (existing != null) throw new IllegalArgumentException("SKU already exists with another name.");
        try (PreparedStatement query = db.prepareStatement("INSERT INTO products (sku,name) VALUES (?,?)")) {
            query.setString(1, product.sku());
            query.setString(2, product.name());
            query.executeUpdate();
        }
        products.put(product.sku(), product);
        return true;
    }

    private boolean insert(Event event) throws SQLException {
        IndexedEvent existing = events.get(event.id());
        if (existing != null) {
            if (existing.event().equals(event)) return false;
            throw new IllegalArgumentException("Operation ID exists with different data.");
        }
        if (!products.containsKey(event.sku())) throw new IllegalArgumentException("Import this SKU in the catalog first.");
        IndexedEvent entry = index(event);
        try (PreparedStatement query = db.prepareStatement("""
                INSERT INTO activity (id,event_date,sku,zone,kind,quantity,purchase_id) VALUES (?,?,?,?,?,?,?)
                """)) {
            query.setString(1, event.id());
            query.setString(2, event.date().toString());
            query.setString(3, event.sku());
            query.setString(4, event.zone());
            query.setString(5, event.kind().name());
            query.setInt(6, event.quantity());
            if (event.purchaseId().isEmpty()) query.setNull(7, Types.VARCHAR);
            else query.setString(7, event.purchaseId());
            query.executeUpdate();
        }
        remember(entry);
        return true;
    }

    synchronized void correct(String id, int quantity) throws SQLException {
        IndexedEvent old = events.get(id);
        if (old == null) throw new IllegalArgumentException("Operation ID not found.");
        if (quantity <= 0) throw new IllegalArgumentException("Quantity must be positive.");
        Event event = old.event();
        if (event.kind() == Kind.PURCHASE && quantity < returnedByPurchase.getOrDefault(id, 0L)) {
            throw new IllegalArgumentException("Quantity cannot be less than units already returned.");
        }
        IndexedEvent updated = index(new Event(id, event.date(), event.sku(), event.zone(),
                event.kind(), quantity, event.purchaseId()));
        try (PreparedStatement query = db.prepareStatement("UPDATE activity SET quantity=? WHERE id=?")) {
            query.setInt(1, quantity);
            query.setString(2, id);
            query.executeUpdate();
        }
        remember(updated);
    }

    synchronized Summary importCsv(Reader input, boolean catalog) throws IOException, SQLException {
        List<List<String>> rows = Csv.read(input);
        List<String> required = catalog ? List.of("sku", "name")
                : List.of("id", "date", "sku", "zone", "type", "quantity", "purchase_id");
        if (rows.isEmpty()) throw new IllegalArgumentException("CSV is empty.");
        List<String> header = rows.getFirst().stream().map(String::strip).toList();
        if (!header.containsAll(required) || new HashSet<>(header).size() != header.size()) {
            throw new IllegalArgumentException("Required CSV columns: " + String.join(", ", required));
        }
        var positions = new ArrayList<Integer>();
        for (String column : required) positions.add(header.indexOf(column));

        int added = 0;
        int duplicates = 0;
        int invalid = 0;
        var errors = new ArrayList<String>();
        var order = new ArrayList<Integer>();
        for (int i = 1; i < rows.size(); i++) {
            if (!rows.get(i).stream().allMatch(String::isBlank)) order.add(i);
        }
        if (!catalog) {
            int type = positions.get(4);
            order.sort(Comparator.comparing(i -> rows.get(i).size() > type
                    && rows.get(i).get(type).strip().equalsIgnoreCase("RETURN")));
        }
        for (int i : order) {
            try {
                List<String> row = rows.get(i);
                if (row.size() != header.size()) throw new IllegalArgumentException("Unexpected column count.");
                List<String> values = positions.stream().map(p -> row.get(p).strip()).toList();
                boolean inserted;
                if (catalog) {
                    inserted = insert(new Product(field(values.get(0), "SKU", 120),
                            field(values.get(1), "product name", 240)));
                } else {
                    Kind kind;
                    try {
                        kind = Kind.valueOf(values.get(4).toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException error) {
                        throw new IllegalArgumentException("Unknown operation type.");
                    }
                    int quantity;
                    try {
                        quantity = Integer.parseInt(values.get(5));
                    } catch (NumberFormatException error) {
                        throw new IllegalArgumentException("Quantity must be a positive integer.");
                    }
                    if (quantity <= 0) throw new IllegalArgumentException("Quantity must be positive.");
                    inserted = insert(new Event(field(values.get(0), "ID", 120), date(values.get(1)),
                            field(values.get(2), "SKU", 120), field(values.get(3), "zone", 120),
                            kind, quantity, values.get(6)));
                }
                if (inserted) added++;
                else duplicates++;
            } catch (IllegalArgumentException error) {
                invalid++;
                if (errors.size() < 20) errors.add("Record " + (i + 1) + ": " + error.getMessage());
            }
        }
        return new Summary(added, duplicates, errors, invalid);
    }

    synchronized Map<String, Object> metadata() {
        var zones = new TreeSet<String>();
        LocalDate min = null;
        LocalDate max = null;
        for (IndexedEvent entry : events.values()) {
            LocalDate date = entry.event().date();
            zones.add(entry.event().zone());
            if (min == null || date.isBefore(min)) min = date;
            if (max == null || date.isAfter(max)) max = date;
        }
        return Map.of("products", List.copyOf(products.values()), "zones", zones,
                "min", Objects.toString(min, ""), "max", Objects.toString(max, ""),
                "operations", events.size());
    }

    synchronized Map<String, Object> dashboard(String sku, String zone, LocalDate start, LocalDate end,
                                                LocalDate previousStart, LocalDate previousEnd) {
        if (end.isBefore(start) || previousEnd.isBefore(previousStart)) {
            throw new IllegalArgumentException("End date must be on or after start date.");
        }
        Scope scope = new Scope(sku, zone);
        Series series = active.get(scope);
        if (series == null) {
            series = new Series();
            for (IndexedEvent entry : events.values()) {
                if (scope.includes(entry.event())) series.add(entry, 1);
            }
            active.put(scope, series);
            if (active.size() > 8) active.remove(active.keySet().iterator().next());
        }
        var chart = new ArrayList<Map<String, Object>>();
        long days = end.toEpochDay() - start.toEpochDay() + 1;
        long step = (days + 59) / 60;
        for (LocalDate first = start; !first.isAfter(end); first = first.plusDays(step)) {
            LocalDate last = first.plusDays(step - 1);
            if (last.isAfter(end)) last = end;
            Totals values = series.totals(first, last);
            chart.add(Map.of("start", first.toString(), "end", last.toString(),
                    "purchased", values.purchased(), "returned", values.returned(),
                    "cancelled", values.cancelled()));
        }
        var recent = new ArrayList<Map<String, Object>>();
        events.values().stream().filter(entry -> scope.includes(entry.event())
                && !entry.attributedDate().isBefore(start) && !entry.attributedDate().isAfter(end))
                .sorted(Comparator.comparing(IndexedEvent::attributedDate).reversed()
                        .thenComparing(entry -> entry.event().id()))
                .limit(60).forEach(entry -> {
                    Event event = entry.event();
                    recent.add(Map.of("id", event.id(), "sku", event.sku(), "zone", event.zone(),
                            "date", event.date().toString(), "attributedDate", entry.attributedDate().toString(),
                            "type", event.kind().name(), "quantity", event.quantity()));
                });
        return Map.of("current", series.totals(start, end).fields(),
                "previous", series.totals(previousStart, previousEnd).fields(),
                "chart", chart, "operations", recent);
    }

    synchronized List<IndexedEvent> snapshot() {
        return List.copyOf(events.values());
    }

    public void close() throws SQLException {
        db.close();
    }
}
