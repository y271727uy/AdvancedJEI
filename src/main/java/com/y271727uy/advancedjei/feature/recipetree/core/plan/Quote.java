package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.PriorityQueue;

/**
 * A first plan for networks with so many recipes that nothing else gets through them in time.
 *
 * <p>Prices spread from the stock upwards, cheapest first, and a recipe only takes part once all of its inputs have a
 * price. So whatever is chosen can never go round in circles. Going back down from the order, every material is asked
 * for only after everything that takes it, so whole batches are known at once. What there is too little of gets dearer,
 * or is made instead of taken, and all of it starts over.
 *
 * <p>Things like catalysts come back in another state, and go round many times although there is only one. They look
 * short at first, but what is left over at the end can be turned back into them.
 */
final class Quote {
    private static final int MAX_ROUNDS = 24;
    private static final double RUNS = 0.1;
    private static final long MAX_AMOUNT = 1L << 44;
    private static final int MAX_TURNS = 64;

    private final int[][] rows;
    private final long[][] amounts;
    private final int[][] makers;
    private final int[][] takers;
    private final long[][] takes;
    private final double[] cost;
    private final int[] inputs;
    private final long[] weight;
    private final long[] stock;
    private final long times;

    private final double[] worth;
    // By which part of the stock it takes, or what it is made from does.
    private final double[] value;
    private final double[] dearer;
    private final BitSet scarce = new BitSet();
    private double perRun;
    private final double[] price;
    // When each material got its price, or -1.
    private final int[] at;
    private final int[] settled;
    private int count;
    private long[] asked;
    // By recipes that were run for something else, or for the same.
    private long[] got;
    private long[] lacking;
    private final boolean sharing;
    private long[] runs;

    private record Offer(double price, int row) {}

    /**
     * The first column is the order, and there is a {@code weight} for each recipe. Others pass on an option. With
     * {@code sharing}, things made along with others count, though that may turn out to be too late for who needs them.
     */
    Quote(List<RouteMix.Column> columns, long[] weight, long[] stock, long times, boolean sharing) {
        this.sharing = sharing;
        this.weight = weight;
        this.stock = stock;
        this.times = times;
        int size = columns.size();
        rows = new int[size][];
        amounts = new long[size][];
        inputs = new int[size];
        int[] made = new int[stock.length], taken = new int[stock.length];
        for (int c = 0; c < size; c++) {
            rows[c] = columns.get(c).rows();
            double[] exact = columns.get(c).amounts();
            amounts[c] = new long[exact.length];
            for (int i = 0; i < exact.length; i++) {
                amounts[c][i] = (long) exact[i];
                if (amounts[c][i] < 0) made[rows[c][i]]++;
                else {
                    taken[rows[c][i]]++;
                    inputs[c]++;
                }
            }
        }
        makers = new int[stock.length][];
        takers = new int[stock.length][];
        takes = new long[stock.length][];
        cost = new double[size];
        for (int row = 0; row < stock.length; row++) {
            makers[row] = new int[made[row]];
            takers[row] = new int[taken[row]];
            takes[row] = new long[taken[row]];
        }
        for (int c = 0; c < size; c++) for (int i = 0; i < rows[c].length; i++) {
            int row = rows[c][i];
            if (amounts[c][i] < 0) makers[row][--made[row]] = c;
            else {
                takers[row][--taken[row]] = c;
                takes[row][taken[row]] = amounts[c][i];
            }
        }
        worth = new double[stock.length];
        value = new double[stock.length];
        dearer = new double[stock.length];
        price = new double[stock.length];
        at = new int[stock.length];
        settled = new int[stock.length];
    }

    /** The cheapest ways to make everything the order needs, as if nothing but raw materials were there. */
    BitSet region(int limit, int choices) {
        appraise();
        runs = new long[rows.length];
        runs[0] = times;
        return nearby(limit, choices);
    }

    private void appraise() {
        for (int row = 0; row < stock.length; row++) {
            worth[row] = stock[row] > 0 ? 1.0 / stock[row] : 1;
            dearer[row] = 1;
            if (makers[row].length > 0) scarce.set(row);
        }
        perRun = 0;
        spread(true);
        for (int row = 0; row < stock.length; row++) value[row] = at[row] >= 0 ? price[row] : worth[row];
    }

    /** How often each column runs, or null if there is no such plan. */
    long[] plan() {
        appraise();
        // At first everything counts the same, then by its value.
        Arrays.fill(worth, 1);
        perRun = 1;
        long[] first = search();
        if (first == null) return null;
        double total = value(first), executions = executions(first);
        System.arraycopy(value, 0, worth, 0, worth.length);
        if (!(total > 0) || !(executions > 0)) return first;
        perRun = RUNS * total / executions;
        long[] second = search();
        if (second == null) {
            runs = first;
            return first;
        }
        return better(second, first) ? second : (runs = first);
    }

    /** Whether the first plan is worth more than the second, by the same measure as {@link Thrift}. */
    boolean better(long[] one, long[] other) {
        return value(one) / Math.max(value(other), 1e-300) + RUNS * executions(one) / Math.max(executions(other), 1) < 1 + RUNS;
    }

    private double executions(long[] plan) {
        double total = 0;
        for (int c = 0; c < weight.length; c++) total += (double) plan[c] * weight[c];
        return total;
    }

    private double value(long[] plan) {
        long[] used = used(plan);
        double total = 0;
        for (int row = 0; row < used.length; row++) total += value[row] * used[row];
        return total;
    }

    private long[] used(long[] plan) {
        long[] used = new long[stock.length];
        for (int c = 0; c < rows.length; c++) if (plan[c] > 0) for (int i = 0; i < rows[c].length; i++) used[rows[c][i]] += amounts[c][i] * plan[c];
        for (int row = 0; row < used.length; row++) used[row] = Math.max(0, used[row]);
        return used;
    }

    private long[] search() {
        scarce.clear();
        Arrays.fill(dearer, 1);
        for (int round = 0; round < MAX_ROUNDS; round++) {
            if (!spread(false)) return null;
            if (order()) return runs;
        }
        return null;
    }

    /** Until the order has all it needs, or to {@code all} there is. */
    private boolean spread(boolean all) {
        Arrays.fill(price, Double.POSITIVE_INFINITY);
        Arrays.fill(at, -1);
        count = 0;
        int[] left = inputs.clone();
        for (int c = 0; c < rows.length; c++) cost[c] = c < weight.length ? perRun * weight[c] : 0;
        var next = new PriorityQueue<Offer>((one, other) -> {
            int order = Double.compare(one.price, other.price);
            return order != 0 ? order : Integer.compare(one.row, other.row);
        });
        for (int row = 0; row < stock.length; row++) if (stock[row] > 0 && !scarce.get(row)) next.add(new Offer(price[row] = worth[row] * dearer[row], row));
        for (int c = 1; c < rows.length; c++) if (left[c] == 0) offer(c, next);
        while (!next.isEmpty()) {
            int row = next.poll().row;
            if (at[row] >= 0) continue;
            settled[count] = row;
            at[row] = count++;
            for (int k = 0; k < takers[row].length; k++) {
                int taker = takers[row][k];
                cost[taker] += price[row] * takes[row][k];
                if (--left[taker] > 0) continue;
                if (taker == 0) {
                    if (!all) return true;
                    continue;
                }
                offer(taker, next);
            }
        }
        return false;
    }

    private void offer(int column, PriorityQueue<Offer> next) {
        double total = cost[column];
        for (int i = 0; i < rows[column].length; i++) if (amounts[column][i] < 0) {
            int row = rows[column][i];
            double each = total / -amounts[column][i];
            if (at[row] < 0 && each < price[row]) next.add(new Offer(price[row] = each, row));
        }
    }

    private double total(int column) {
        double total = column < weight.length ? perRun * weight[column] : 0;
        for (int i = 0; i < rows[column].length; i++) if (amounts[column][i] > 0) total += price[rows[column][i]] * amounts[column][i];
        return total;
    }

    /** Whether the recipe only takes what was there before its product. */
    private boolean ready(int column, int row) {
        for (int i = 0; i < rows[column].length; i++) if (amounts[column][i] > 0) {
            int each = at[rows[column][i]];
            if (each < 0 || each >= at[row]) return false;
        }
        return true;
    }

    /** From the order down to the stock. False if something is short, which then costs more. */
    private boolean order() {
        asked = new long[stock.length];
        got = new long[stock.length];
        lacking = new long[stock.length];
        runs = new long[rows.length];
        boolean enough = run(0, times), lacks = false;
        for (int k = count - 1; k >= 0 && enough; k--) {
            int row = settled[k];
            long need = asked[row] - stock[row] - (sharing ? got[row] : 0);
            if (need <= 0) continue;
            if (makers[row].length == 0) {
                dearer[row] *= 1 + Math.min(4, (double) need / Math.max(1, stock[row]));
                enough = false;
                break;
            }
            while (need > 0) {
                int best = -1;
                long most = 0;
                double least = Double.POSITIVE_INFINITY;
                for (int maker : makers[row]) if (maker != 0 && ready(maker, row)) {
                    long yield = made(maker, row), some = (need + yield - 1) / yield;
                    for (int i = 0; i < rows[maker].length; i++) if (amounts[maker][i] > 0 && makers[rows[maker][i]].length == 0) {
                        some = Math.min(some, (stock[rows[maker][i]] - asked[rows[maker][i]]) / amounts[maker][i]);
                    }
                    // Small orders waste most of a large batch.
                    double each = total(maker) / Math.min(need, yield);
                    if (some <= 0 || each >= least) continue;
                    // Until the rest is better off with another batch size.
                    if (yield <= need) some = Math.min(some, need / yield);
                    best = maker;
                    most = some;
                    least = each;
                }
                if (best < 0) break;
                if (!run(best, most)) return false;
                need -= most * made(best, row);
                if (!sharing) got[row] = 0;
            }
            if (need > 0) {
                lacking[row] = need;
                lacks = true;
            }
        }
        if (!enough || !lacks) return enough;
        long[] spare = new long[stock.length];
        for (int c = 0; c < rows.length; c++) if (runs[c] > 0) for (int i = 0; i < rows[c].length; i++) spare[rows[c][i]] -= amounts[c][i] * runs[c];
        for (int k = count - 1; k >= 0; k--) {
            int row = settled[k];
            if (lacking[row] == 0 || turned(row, spare)) continue;
            enough = false;
            if (stock[row] > 0 && !scarce.get(row)) scarce.set(row);
            else for (int maker : makers[row]) for (int i = 0; i < rows[maker].length; i++) {
                int input = rows[maker][i];
                if (amounts[maker][i] > 0 && makers[input].length == 0 && asked[input] + amounts[maker][i] > stock[input]) dearer[input] *= 2;
            }
        }
        return enough;
    }

    /** Whether what is missing can be had one by one from something left over. */
    private boolean turned(int row, long[] spare) {
        long need = -spare[row] - stock[row];
        if (need <= 0) return true;
        var by = new java.util.HashMap<Integer, Integer>();
        var open = new java.util.ArrayDeque<Integer>();
        by.put(row, -1);
        open.add(row);
        while (!open.isEmpty() && by.size() < MAX_TURNS) {
            int to = open.poll();
            for (int maker : makers[to]) {
                if (maker == 0 || rows[maker].length != 2) continue;
                int input = amounts[maker][0] > 0 ? 0 : 1, from = rows[maker][input];
                if (amounts[maker][input] != 1 || amounts[maker][1 - input] != -1 || by.containsKey(from)) continue;
                by.put(from, maker);
                if (spare[from] < need) {
                    open.add(from);
                    continue;
                }
                spare[from] -= need;
                spare[row] += need;
                for (int at = from; at != row; ) {
                    int next = by.get(at);
                    runs[next] += need;
                    at = rows[next][0] == at ? rows[next][1] : rows[next][0];
                }
                return true;
            }
        }
        return false;
    }

    private boolean run(int column, long by) {
        runs[column] += by;
        for (int i = 0; i < rows[column].length; i++) if (amounts[column][i] > 0) {
            if (by > MAX_AMOUNT / amounts[column][i]) return false;
            asked[rows[column][i]] += amounts[column][i] * by;
            if (asked[rows[column][i]] > MAX_AMOUNT) return false;
        } else {
            if (by > MAX_AMOUNT / -amounts[column][i]) return false;
            got[rows[column][i]] -= amounts[column][i] * by;
        }
        return true;
    }

    private long made(int column, int row) {
        for (int i = 0; i < rows[column].length; i++) if (rows[column][i] == row) return -amounts[column][i];
        return 0;
    }

    /** What the plan runs, and the cheapest other ways to make the same with all they need. Up to {@code limit}. */
    BitSet nearby(int limit, int choices) {
        var result = new BitSet();
        var seen = new BitSet();
        var open = new ArrayList<Integer>();
        result.set(0);
        for (int c = 0; c < rows.length; c++) if (runs[c] > 0) {
            result.set(c);
            for (int i = 0; i < rows[c].length; i++) if (amounts[c][i] > 0 && !seen.get(rows[c][i])) {
                seen.set(rows[c][i]);
                open.add(rows[c][i]);
            }
        }
        int size = result.cardinality();
        for (int next = 0; next < open.size() && size < limit; next++) {
            int row = open.get(next);
            var best = new ArrayList<Integer>();
            for (int maker : makers[row]) if (maker != 0 && total(maker) < Double.POSITIVE_INFINITY) best.add(maker);
            // Options of an input all stay, as they come as a whole.
            if (best.size() > choices && best.get(0) < weight.length) {
                best.sort((one, other) -> Double.compare(total(one) / made(one, row), total(other) / made(other, row)));
                best.subList(choices, best.size()).clear();
            }
            for (int maker : best) if (!result.get(maker)) {
                result.set(maker);
                size++;
                for (int i = 0; i < rows[maker].length; i++) if (amounts[maker][i] > 0 && !seen.get(rows[maker][i])) {
                    seen.set(rows[maker][i]);
                    open.add(rows[maker][i]);
                }
            }
        }
        return result;
    }
}
