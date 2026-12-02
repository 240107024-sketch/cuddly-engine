import java.util.*;

final class Benchmark {
    private record Operation(int first, int last, long quantity) {
        boolean update() { return quantity != 0; }
    }

    static List<Map<String, Object>> run(List<Store.IndexedEvent> events) {
        if (events.isEmpty()) throw new IllegalArgumentException("Import operational data first.");
        int first = events.stream().mapToInt(e -> Store.day(e.attributedDate())).min().orElseThrow();
        int last = events.stream().mapToInt(e -> Store.day(e.attributedDate())).max().orElseThrow();
        int days = last - first + 1;
        var postings = new ArrayList<Operation>();
        var dates = new TreeSet<Integer>();
        for (Store.IndexedEvent event : events) {
            int day = Store.day(event.attributedDate()) - first;
            dates.add(day);
            long quantity = switch (event.event().kind()) {
                case PURCHASE, INVOICE -> event.event().quantity();
                case RETURN -> -event.event().quantity();
                case NOT_COLLECTED, CANCELLATION -> 0;
            };
            if (quantity != 0) postings.add(new Operation(day, day, quantity));
        }
        if (postings.isEmpty()) throw new IllegalArgumentException("No purchases or linked returns to benchmark.");
        Collections.shuffle(postings, new Random(222));
        int initialCount = postings.size() / 2;
        List<Operation> initial = postings.subList(0, initialCount);
        var results = new ArrayList<Map<String, Object>>();
        for (int readsPerUpdate : new int[]{9, 1}) {
            List<Integer> occupiedDays = List.copyOf(dates);
            var random = new Random(222);
            var workload = new ArrayList<Operation>();
            for (int i = initialCount; i < postings.size(); i++) {
                workload.add(postings.get(i));
                for (int r = 0; r < readsPerUpdate; r++) {
                    int left = occupiedDays.get(random.nextInt(occupiedDays.size()));
                    int right = occupiedDays.get(random.nextInt(occupiedDays.size()));
                    workload.add(new Operation(Math.min(left, right), Math.max(left, right), 0));
                }
            }
            validate(days, initial, workload);
            long[] fenwick = new long[7];
            long[] prefix = new long[7];
            for (int trial = -3; trial < 7; trial++) {
                RangeIndex a = new FenwickTree(days);
                RangeIndex b = new PrefixSums(days);
                populate(a, initial);
                populate(b, initial);
                long aTime;
                long bTime;
                if (trial % 2 == 0) {
                    aTime = measure(a, workload);
                    bTime = measure(b, workload);
                } else {
                    bTime = measure(b, workload);
                    aTime = measure(a, workload);
                }
                if (trial >= 0) {
                    fenwick[trial] = aTime;
                    prefix[trial] = bTime;
                }
            }
            Arrays.sort(fenwick);
            Arrays.sort(prefix);
            int updates = postings.size() - initialCount;
            results.add(Map.of("days", days, "initial", initialCount, "updates", updates,
                    "queries", updates * readsPerUpdate, "validated", true,
                    "fenwickMs", fenwick[3] / 1e6, "prefixMs", prefix[3] / 1e6,
                    "start", Store.FIRST.plusDays(first).toString(),
                    "end", Store.FIRST.plusDays(last).toString()));
        }
        return results;
    }

    private static void validate(int days, List<Operation> initial, List<Operation> workload) {
        var fenwick = new FenwickTree(days);
        var prefix = new PrefixSums(days);
        var expected = new long[days];
        populate(fenwick, initial);
        populate(prefix, initial);
        initial.forEach(op -> expected[op.first()] += op.quantity());
        for (Operation op : workload) {
            if (op.update()) {
                fenwick.add(op.first(), op.quantity());
                prefix.add(op.first(), op.quantity());
                expected[op.first()] += op.quantity();
            } else {
                long total = 0;
                for (int i = op.first(); i <= op.last(); i++) total += expected[i];
                if (fenwick.sum(op.first(), op.last()) != total || prefix.sum(op.first(), op.last()) != total) {
                    throw new IllegalStateException("Range sum verification failed.");
                }
            }
        }
    }

    private static void populate(RangeIndex index, List<Operation> initial) {
        for (Operation op : initial) index.add(op.first(), op.quantity());
    }

    private static volatile long resultSink;

    private static long measure(RangeIndex index, List<Operation> workload) {
        long total = 0;
        long start = System.nanoTime();
        for (Operation op : workload) {
            if (op.update()) index.add(op.first(), op.quantity());
            else total += index.sum(op.first(), op.last());
        }
        long elapsed = System.nanoTime() - start;
        resultSink = total;
        return elapsed;
    }
}
