package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import java.util.Arrays;
import java.util.BitSet;

/** The same recipe in several batch sizes, and how to do something so and so many times with the least effort. */
final class Batches {
    static final int MAX_EXACT = 8_192;
    private static final int MAX_WORK = 1_000_000;
    // Fewer executions if the effort is the same.
    private static final double EXECUTION = 1e-6;

    private final long[] factors;
    private final double[] efforts;
    private final int best;
    // The least effort for small amounts, and the batch to take for it.
    private double[] least = {0};
    private int[] last = {0};
    private final int limit;

    /**
     * Independent batches consuming the same stock in proportion to their yield. Minimize weight, then
     * stock, executions, then distinct recipes. Unlike split, this needs no unit batch. Null leaves the general search in charge.
     */
    static int[] cover(int[] sizes, long[] weights, int need, int capacity) {
        int largest = 0;
        for (int size : sizes) if (size <= capacity) largest = Math.max(largest, size);
        // A larger surplus would let us remove a whole batch without increasing cost.
        int top = Math.min(capacity, need + largest - 1);
        if (top < need || top > MAX_EXACT || (long) top * sizes.length > 2L * MAX_WORK) return null;

        int[] single = new int[largest + 1];
        Arrays.fill(single, -1);
        for (int i = 0; i < sizes.length; i++) {
            int size = sizes[i];
            if (size <= largest && (single[size] < 0 || weights[i] < weights[single[size]])) single[size] = i;
        }
        Bound bound = bound(single, weights, need, top);
        BitSet reachable = new BitSet(top + 1);
        reachable.set(0);
        long[] cost = new long[top + 1];
        Arrays.fill(cost, Long.MAX_VALUE);
        cost[0] = 0;
        int[] runs = new int[top + 1], kinds = new int[top + 1];
        // Keep the choices for each prefix of sizes. A later tie can change which recipe ends a sum,
        // so following only the final predecessor array could count the same recipe twice.
        BitSet[] taken = new BitSet[largest + 1];
        // Reserve the cheapest rate for the final fill, so its multiples don't crowd the reachable set.
        for (int size = 1; size <= largest; size++) {
            if (size == bound.unit) continue;
            int batch = single[size];
            if (batch < 0) continue;
            long weight = weights[batch];
            if (weight * bound.unit - bound.price * size > bound.slack) continue;
            // Smaller batches can already replace this one. Keep ties for the execution count.
            if (cost[size] < weight) continue;
            if (weight < 0 || weight > (Long.MAX_VALUE - 1) / top) return null;
            BitSet here = taken[size] = new BitSet(top + 1);
            for (int prev = 0; prev >= 0 && prev <= top - size; prev = reachable.nextSetBit(prev + 1)) {
                int sum = prev + size;
                long with = cost[prev] + weight;
                if (with > cost[sum] || with == cost[sum] && runs[prev] + 1 > runs[sum]) continue;
                if (with * bound.unit - bound.price * sum > bound.slack) continue;
                int distinct = kinds[prev] + (here.get(prev) ? 0 : 1);
                // Prefer this size on a full tie: another copy can then be added without a new kind.
                if (with == cost[sum] && runs[prev] + 1 == runs[sum] && distinct > kinds[sum]) continue;
                cost[sum] = with;
                runs[sum] = runs[prev] + 1;
                kinds[sum] = distinct;
                here.set(sum);
                reachable.set(sum);
            }
        }
        // For each partial sum, more than the minimum fill can only increase cost or stock.
        int best = -1, fill = 0, made = 0, executions = 0, distinct = 0;
        long least = Long.MAX_VALUE;
        for (int sum = reachable.nextSetBit(bound.unit == 0 ? need : 0); sum >= 0; sum = reachable.nextSetBit(sum + 1)) {
            int bulk = sum >= need ? 0 : (need - sum + bound.unit - 1) / bound.unit;
            int total = sum + bulk * bound.unit;
            if (total > top) continue;
            long weight = cost[sum] + bulk * bound.price;
            int count = runs[sum] + bulk;
            int used = kinds[sum] + (bulk == 0 ? 0 : 1);
            if (weight > least || weight == least && (total > made || total == made &&
                (count > executions || count == executions && used >= distinct))) continue;
            best = sum;
            fill = bulk;
            made = total;
            executions = count;
            distinct = used;
            least = weight;
        }
        if (best < 0) return null;
        int[] times = new int[sizes.length];
        if (fill > 0) times[single[bound.unit]] = fill;
        for (int size = largest; size > 0 && best > 0; size--) {
            if (taken[size] == null) continue;
            while (taken[size].get(best)) {
                times[single[size]]++;
                best -= size;
            }
        }
        return times;
    }

    /**
     * Bound the cost by combining the cheapest per unit batch with copies of one other size.
     * At rate price/unit even fractional batches cost need*price/unit. Each use of a size adds
     * its premium over that rate. Keep equality for the stock, execution and recipe tie breaks.
     */
    private record Bound(int unit, long price, long slack) {}

    private static Bound bound(int[] single, long[] weights, int need, int top) {
        int unit = 0;
        long price = 0;
        for (int size = 1; size < single.length; size++) if (single[size] >= 0) {
            long weight = weights[single[size]];
            // Leave very large weights to the ordinary DP without scaling.
            if (weight < 0 || weight > Long.MAX_VALUE / top / top) return new Bound(0, 0, Long.MAX_VALUE);
            if (unit == 0 || weight * unit < price * size) {
                unit = size;
                price = weight;
            }
        }
        long upper = Long.MAX_VALUE;
        for (int size = 1; size < single.length; size++) if (single[size] >= 0) {
            long weight = weights[single[size]];
            for (int made = 0, copies = 0; made <= top && copies <= unit; made += size, copies++) {
                int bulk = Math.max(0, (need - made + unit - 1) / unit);
                if (made + bulk * unit <= top) upper = Math.min(upper, bulk * price + copies * weight);
                if (made >= need) break;
                // Try replacing the last full batch by an exact remainder.
                int tail = single[need - made - (bulk - 1) * unit];
                if (tail >= 0) upper = Math.min(upper, (bulk - 1) * price + copies * weight + weights[tail]);
            }
        }
        if (upper == Long.MAX_VALUE) return new Bound(0, 0, Long.MAX_VALUE);
        return new Bound(unit, price, upper * unit - need * price);
    }

    /** One of the {@code factors} has to be 1. */
    Batches(long[] factors, long[] weights) {
        this.factors = factors;
        efforts = Arrays.stream(weights).mapToDouble(weight -> weight + EXECUTION).toArray();
        int best = 0;
        long largest = 1;
        for (int i = 0; i < factors.length; i++) {
            if (efforts[i] * factors[best] < efforts[best] * factors[i]) best = i;
            largest = Math.max(largest, factors[i]);
        }
        this.best = best;
        limit = (int) Math.min(Math.min(MAX_EXACT, MAX_WORK / factors.length), Math.max(64, Math.min(MAX_EXACT, largest) * 4));
    }

    int count() { return factors.length; }

    long factor(int index) { return factors[index]; }

    double effort(int index) { return efforts[index]; }

    /** What one time takes in the best batches. */
    double rate() { return efforts[best] / factors[best]; }

    double effort(long times) {
        long bulk = bulk(times), rest = times - bulk * factors[best];
        double effort = bulk * efforts[best];
        if (rest > limit) for (int i : descending()) {
            effort += rest / factors[i] * efforts[i];
            rest %= factors[i];
        }
        else {
            prepare((int) rest);
            effort += least[(int) rest];
        }
        return effort;
    }

    /** How often to run each batch size. */
    long[] split(long times) {
        long[] result = new long[factors.length];
        result[best] = bulk(times);
        long rest = times - result[best] * factors[best];
        if (rest > limit) for (int i : descending()) {
            result[i] += rest / factors[i];
            rest %= factors[i];
        }
        else {
            prepare((int) rest);
            for (int left = (int) rest; left > 0; left -= (int) factors[last[left]]) result[last[left]]++;
        }
        return result;
    }

    // The best size does all but the last few.
    private long bulk(long times) {
        if (times <= limit) return 0;
        return factors[best] > limit / 2 ? times / factors[best] : (times - limit / 2) / factors[best];
    }

    private int[] descending() {
        return java.util.stream.IntStream.range(0, factors.length).boxed()
            .sorted((one, other) -> Long.compare(factors[other], factors[one])).mapToInt(Integer::intValue).toArray();
    }

    private void prepare(int amount) {
        int from = least.length;
        if (amount < from) return;
        int to = Math.min(limit, Math.max(amount, 2 * from));
        least = Arrays.copyOf(least, to + 1);
        last = Arrays.copyOf(last, to + 1);
        for (int sum = from; sum <= to; sum++) {
            least[sum] = Double.POSITIVE_INFINITY;
            for (int i = 0; i < factors.length; i++) if (factors[i] <= sum) {
                double with = least[sum - (int) factors[i]] + efforts[i];
                if (with < least[sum]) {
                    least[sum] = with;
                    last[sum] = i;
                }
            }
        }
    }
}
