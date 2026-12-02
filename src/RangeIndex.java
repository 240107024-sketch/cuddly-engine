interface RangeIndex {
    void add(int day, long quantity);
    long sum(int first, int last);
}

final class FenwickTree implements RangeIndex {
    private final long[] tree;

    FenwickTree(int days) {
        tree = new long[days + 1];
    }

    public void add(int day, long quantity) {
        for (int i = day + 1; i < tree.length; i += i & -i) {
            tree[i] += quantity;
        }
    }

    private long prefix(int endExclusive) {
        long total = 0;
        for (int i = endExclusive; i > 0; i -= i & -i) {
            total += tree[i];
        }
        return total;
    }

    public long sum(int first, int last) {
        return prefix(last + 1) - prefix(first);
    }
}

final class PrefixSums implements RangeIndex {
    private final long[] sums;

    PrefixSums(int days) {
        sums = new long[days + 1];
    }

    public void add(int day, long quantity) {
        for (int i = day + 1; i < sums.length; i++) {
            sums[i] += quantity;
        }
    }

    public long sum(int first, int last) {
        return sums[last + 1] - sums[first];
    }
}
