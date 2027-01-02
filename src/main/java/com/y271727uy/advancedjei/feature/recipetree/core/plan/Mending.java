package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Repairs a plan in whole batches that is short of a few things. With hardly anything to spare, shares never round to a
 * plan that works, but often there is one nearby: run another recipe for some of the batches, or take something else
 * from a tag, so that what is missing moves on until it ends up where something is left.
 *
 * <p>Looks for whole numbers x with A x &lt;= limit. Each step picks something that is short and makes the best change
 * that helps it, alone or together with one that makes up for the first. Undoing a change is forbidden for a while, and
 * what stays short counts more and more, so the search does not get stuck. It proves nothing if it finds nothing.
 */
final class Mending {
    private static final long MAX_AMOUNT = 1L << 44;
    // Sums of these fit as well, whatever uses or makes them.
    private static final int MAX_CHOICES = 48;
    private static final int MAX_SIZES = 8;

    private final int[][] rows;
    private final long[][] amounts;
    // What uses each row, and what supplies it.
    private final int[][] users;
    private final int[][] makers;
    private final BitSet fixed;
    private final long[] runs;
    // How much is missing of each row. Negative if something is left.
    private final long[] missing;
    private final long[] weight;
    private final int[] shorts;
    private final int[] shortAt;
    private int shortCount;
    private final long[] noMore;
    private final long[] noLess;
    private final long[] sizes = new long[MAX_SIZES];
    private final SplittableRandom random = new SplittableRandom(42);
    private long now;
    private long effort;
    private long lacking;
    private long least;
    private boolean broken;

    private double bestGain;
    private int bestFirst, bestSecond;
    private long bestFirstBy, bestSecondBy;

    /** {@code runs} is the plan to start from. What is {@code fixed} must not change. */
    Mending(List<RouteMix.Column> columns, long[] limit, long[] runs, BitSet fixed) {
        int count = columns.size();
        rows = new int[count][];
        amounts = new long[count][];
        this.runs = runs;
        this.fixed = fixed;
        missing = new long[limit.length];
        int[] use = new int[limit.length], make = new int[limit.length];
        for (int i = 0; i < missing.length; i++) missing[i] = -Math.min(limit[i], MAX_AMOUNT);
        for (int c = 0; c < count; c++) {
            rows[c] = columns.get(c).rows();
            amounts[c] = Arrays.stream(columns.get(c).amounts()).mapToLong(amount -> (long) amount).toArray();
            if (runs[c] > MAX_AMOUNT) broken = true;
            for (int i = 0; i < rows[c].length; i++) {
                if (Math.abs(amounts[c][i]) > 1 << 14) broken = true;
                missing[rows[c][i]] += broken ? 0 : amounts[c][i] * runs[c];
                (amounts[c][i] > 0 ? use : make)[rows[c][i]]++;
            }
        }
        users = new int[limit.length][];
        makers = new int[limit.length][];
        Arrays.setAll(users, i -> new int[use[i]]);
        Arrays.setAll(makers, i -> new int[make[i]]);
        for (int c = 0; c < count; c++) for (int i = 0; i < rows[c].length; i++) {
            int row = rows[c][i];
            if (amounts[c][i] > 0) users[row][--use[row]] = c;
            else makers[row][--make[row]] = c;
        }
        weight = new long[limit.length];
        Arrays.fill(weight, 1);
        shorts = new int[limit.length];
        shortAt = new int[limit.length];
        Arrays.fill(shortAt, -1);
        for (int i = 0; i < missing.length; i++) if (missing[i] > 0) {
            mark(i);
            lacking += missing[i];
        }
        least = lacking;
        noMore = new long[count];
        noLess = new long[count];
    }

    boolean done() { return !broken && shortCount == 0; }

    long least() { return least; }

    long effort() { return effort; }

    long[] runs() { return runs; }

    /** Returns false if there is nothing more to do. */
    boolean step() {
        if (broken || shortCount == 0) return false;
        now++;
        int row = shorts[random.nextInt(shortCount)];
        bestGain = Double.POSITIVE_INFINITY;
        look(row, users[row], -1);
        look(row, makers[row], 1);
        if (bestGain == Double.POSITIVE_INFINITY) {
            weight[row]++;
            effort += 16;
            return true;
        }
        if (bestGain >= 0) for (int i = 0; i < shortCount; i++) weight[shorts[i]]++;
        commit(bestFirst, bestFirstBy);
        if (bestSecondBy != 0) commit(bestSecond, bestSecondBy);
        least = Math.min(least, lacking);
        return true;
    }

    private void look(int row, int[] columns, int way) {
        if (columns.length == 0) return;
        int from = columns.length > MAX_CHOICES ? random.nextInt(columns.length) : 0;
        for (int k = Math.min(columns.length, MAX_CHOICES); k > 0; k--, from++) {
            int column = columns[from % columns.length];
            if (fixed.get(column) || way < 0 && runs[column] == 0) continue;
            long helps = Math.abs(amount(column, row));
            int count = 0;
            sizes[count++] = 1;
            count = size(count, (missing[row] + helps - 1) / helps);
            // As much as another recipe makes at once, so that nothing is left over.
            for (int i = 0; i < rows[column].length; i++) if (amounts[column][i] * way > 0) {
                long mine = Math.abs(amounts[column][i]);
                for (int other : makers[rows[column][i]]) if (other != column) {
                    long theirs = Math.abs(amount(other, rows[column][i]));
                    count = size(count, theirs / gcd(theirs, mine));
                }
            }
            for (int i = 0; i < count; i++) if (way > 0 || sizes[i] <= runs[column]) consider(column, way * sizes[i]);
        }
    }

    private int size(int count, long size) {
        for (int i = 0; i < count; i++) if (sizes[i] == size) return count;
        if (count == MAX_SIZES) return count;
        sizes[count] = size;
        return count + 1;
    }

    private void consider(int first, long by) {
        if (runs[first] + by > MAX_AMOUNT) return;
        double[] gain = {0};
        long before = change(first, by, gain);
        boolean allowed = now >= (by > 0 ? noMore : noLess)[first];
        offer(first, by, 0, 0, gain[0], before, allowed);
        for (int i = 0; i < rows[first].length; i++) {
            int row = rows[first][i];
            if (amounts[first][i] * by <= 0 || missing[row] <= 0) continue;
            for (int second : makers[row]) {
                if (second == first || fixed.get(second)) continue;
                long makes = -amount(second, row);
                long more = (missing[row] + makes - 1) / makes;
                if (runs[second] + more > MAX_AMOUNT) continue;
                double[] both = {gain[0]};
                long lack = before + peek(second, more, both);
                offer(first, by, second, more, both[0], lack, allowed && now >= noMore[second]);
            }
        }
        change(first, -by, gain);
    }

    private void offer(int first, long by, int second, long more, double gain, long lack, boolean allowed) {
        if (!allowed && lacking + lack >= least) return;
        gain += random.nextDouble() * 0.5;
        if (gain >= bestGain) return;
        bestGain = gain;
        bestFirst = first;
        bestFirstBy = by;
        bestSecond = second;
        bestSecondBy = more;
    }

    /** Returns how much more is missing in total, and adds the same by weight to {@code gain}. */
    private long change(int column, long by, double[] gain) {
        long total = peek(column, by, gain);
        for (int i = 0; i < rows[column].length; i++) missing[rows[column][i]] += amounts[column][i] * by;
        return total;
    }

    private long peek(int column, long by, double[] gain) {
        long total = 0;
        effort += rows[column].length;
        for (int i = 0; i < rows[column].length; i++) {
            int row = rows[column][i];
            long more = Math.max(0, missing[row] + amounts[column][i] * by) - Math.max(0, missing[row]);
            total += more;
            gain[0] += (double) more * weight[row];
        }
        return total;
    }

    private void commit(int column, long by) {
        lacking += change(column, by, new double[1]);
        runs[column] += by;
        (by > 0 ? noLess : noMore)[column] = now + 3 + random.nextInt(10);
        for (int row : rows[column]) {
            if (missing[row] > 0) mark(row);
            else if (shortAt[row] >= 0) {
                int last = shorts[--shortCount];
                shorts[shortAt[row]] = last;
                shortAt[last] = shortAt[row];
                shortAt[row] = -1;
            }
        }
    }

    private void mark(int row) {
        if (shortAt[row] >= 0) return;
        shortAt[row] = shortCount;
        shorts[shortCount++] = row;
    }

    private long amount(int column, int row) {
        for (int i = 0; i < rows[column].length; i++) if (rows[column][i] == row) return amounts[column][i];
        return 0;
    }

    private static long gcd(long a, long b) { return b == 0 ? a : gcd(b, a % b); }
}
