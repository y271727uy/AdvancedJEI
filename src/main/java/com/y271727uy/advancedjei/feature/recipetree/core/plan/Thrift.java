package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Random;
import java.util.function.Predicate;

/**
 * Makes a plan that works cheaper, and keeps it working all the time. So it can stop whenever there is no more time.
 *
 * <p>Every change goes the same way: some recipes run less or more, what is missing then is made in the way that seems
 * cheapest, and whatever became superfluous goes as well. If the whole is no better, it is undone. It starts with a
 * single recipe, or the best mix of batches for a single material. Once that does not help any more, larger parts of the
 * plan are taken out and built anew with slightly different prices.
 *
 * <p>Materials come first, then executions, then the number of different recipes. Materials count by which part of the
 * stock they use up, as nothing else tells a diamond from a cobblestone. What can be made is worth what it is made from.
 */
final class Thrift {
    // Using ten percent less time is worth one percent more materials.
    private static final double RUNS = 0.1;
    private static final double KINDS = 0.01;
    // Improvements below that are not worth looking for.
    private static final double LITTLE = 0.001;
    private static final long MAX_AMOUNT = 1L << 44;
    // So that sums still fit.
    private static final long MAX_TOTAL = 1L << 56;
    private static final int MAX_CHANGES = 400;
    private static final int MAX_SWEEPS = 64;
    // Up to that amount, the best mix of batches is calculated exactly. Above, the best recipe makes the rest.
    private static final int MAX_MIXED = 4_096;
    private static final int MAX_MIXING = 2_000_000;
    // For how long parts are built anew without success.
    private static final long MAX_REBUILDING = 150_000;

    private final int[][] rows;
    private final long[][] amounts;
    private final int[][] makers;
    // The first ones are recipes. The others only pass on one option of an input.
    private final int recipes;
    // What one execution counts, on average if there are several batch sizes.
    private final double[] weight;
    // For recipes that come in several batch sizes, otherwise null.
    private final Batches[] batches;
    // Whether recipes can still be put in an order, or null if that goes without saying.
    private final Predicate<long[]> runnable;
    // Materials may be saved, but not by running more.
    private final boolean brief;
    // What the plan needs but gives back. That does not change, but it is part of what the plan is worth.
    private final double lent;
    private final BitSet fixed;
    private final long[] stock;
    private final long[] runs;
    // How much is taken from stock, or left over if negative.
    private final long[] taken;
    private final double[] worth;
    private final double[] cost;
    private double perRun;
    private double perKind;
    private double score;
    // By how much more is run since the last change that was kept.
    private double longer;
    private boolean broken;
    private boolean unchanged = true;

    private final int[] changed = new int[MAX_CHANGES];
    private final long[] changedBy = new long[MAX_CHANGES];
    private int changes;
    private final int[] open;
    private final boolean[] isOpen;
    private int opened;

    private int next;
    private int size;
    private boolean better;
    // The same, but since everything was weighed.
    private boolean worthwhile;
    private long effort;

    // For how much the makers were mixed last time.
    private final long[] mixed;
    private final Random random = new Random(1);
    // How much dearer a recipe seems for now, or null.
    private double[] bias;
    private int[] active;
    private long rebuilding;

    /**
     * {@code runs} has to be a plan that works. What is {@code fixed} may run less if it is not needed, but is not
     * replaced. There is a {@code weight} for each recipe, which are the first columns, and maybe {@code batches}.
     * A {@code brief} plan does not get longer, whatever that would save. It may have {@code lent} that many materials as
     * a whole without using them up.
     */
    Thrift(List<RouteMix.Column> columns, long[] weight, Batches[] batches, long[] stock, long[] runs, BitSet fixed, Predicate<long[]> runnable, boolean brief, double lent) {
        int count = columns.size();
        this.weight = new double[weight.length];
        Arrays.setAll(this.weight, c -> batches[c] == null ? weight[c] : batches[c].rate());
        this.batches = batches;
        this.runnable = runnable;
        this.brief = brief;
        this.lent = lent;
        recipes = weight.length;
        this.stock = Arrays.stream(stock).map(each -> Math.min(each, MAX_TOTAL)).toArray();
        this.runs = runs;
        this.fixed = fixed;
        rows = new int[count][];
        amounts = new long[count][];
        taken = new long[stock.length];
        worth = new double[stock.length];
        cost = new double[stock.length];
        open = new int[stock.length];
        mixed = new long[stock.length];
        isOpen = new boolean[stock.length];
        int[] made = new int[stock.length];
        for (int c = 0; c < count && !broken; c++) {
            rows[c] = columns.get(c).rows();
            amounts[c] = Arrays.stream(columns.get(c).amounts()).mapToLong(amount -> (long) amount).toArray();
            if (runs[c] < 0 || runs[c] > MAX_AMOUNT) broken = true;
            for (int i = 0; i < rows[c].length && !broken; i++) {
                if (excessive(runs[c], amounts[c][i])) broken = true;
                else taken[rows[c][i]] += amounts[c][i] * runs[c];
                if (amounts[c][i] < 0) made[rows[c][i]]++;
            }
        }
        makers = new int[stock.length][];
        if (broken) return;
        Arrays.setAll(makers, i -> new int[made[i]]);
        for (int c = 0; c < count; c++) for (int i = 0; i < rows[c].length; i++) {
            if (amounts[c][i] < 0) makers[rows[c][i]][--made[rows[c][i]]] = c;
        }
        for (int row = 0; row < stock.length; row++) if (taken[row] > this.stock[row]) broken = true;
        if (!broken) broken = !weigh();
    }

    /** False if there is nothing to gain. */
    private boolean weigh() {
        for (int row = 0; row < worth.length; row++) worth[row] = stock[row] > 0 ? 1.0 / stock[row] : Double.POSITIVE_INFINITY;
        price(worth, 0);
        double value = lent, executions = 0;
        int kinds = 0;
        for (int row = 0; row < worth.length; row++) if (taken[row] > 0) value += worth[row] * taken[row];
        for (int c = 0; c < recipes; c++) if (runs[c] > 0) {
            executions += executions(c, runs[c]);
            kinds++;
        }
        if (!(value > lent) || !Double.isFinite(value) || !(executions > 0)) return false;
        for (int row = 0; row < worth.length; row++) worth[row] /= value;
        perRun = RUNS / executions;
        perKind = KINDS / kinds;
        score = 1 + RUNS + KINDS;
        // No plan can do with less than if every material was there without limit at its best price. That does not hold
        // for what is made together, as each part is charged with all of it.
        if (Arrays.stream(amounts).noneMatch(each -> Arrays.stream(each).filter(amount -> amount < 0).count() > 1)) {
            for (int row = 0; row < cost.length; row++) cost[row] = stock[row] > 0 ? worth[row] : Double.POSITIVE_INFINITY;
            spread(cost, perRun);
            double least = lent / value + perRun * weight[0] * runs[0];
            for (int i = 0; i < rows[0].length; i++) if (amounts[0][i] > 0) least += cost[rows[0][i]] * amounts[0][i] * runs[0];
            if (least >= (1 + RUNS) * (1 - LITTLE)) return false;
        }
        // To choose between recipes, what it takes to make more when the stock is used up.
        System.arraycopy(worth, 0, cost, 0, cost.length);
        price(cost, perRun);
        return true;
    }

    private double executions(int column, long times) {
        return times <= 0 ? 0 : batches[column] == null ? weight[column] * times : batches[column].effort(times);
    }

    /** Keeps the prices of what comes from stock only, and derives the others. */
    private void price(double[] price, double run) {
        double[] known = price.clone();
        for (int row = 0; row < price.length; row++) if (makers[row].length > 0) price[row] = Double.POSITIVE_INFINITY;
        spread(price, run);
        // What cannot be made from scratch, like blocks and ingots without any ore.
        boolean more = false;
        for (int row = 0; row < price.length; row++) if (stock[row] > 0 && price[row] == Double.POSITIVE_INFINITY) {
            price[row] = known[row];
            more = true;
        }
        if (more) spread(price, run);
    }

    /** Everything costs what the cheapest recipe takes. Around a loop that gains something, that sinks until it is stopped. */
    private void spread(double[] price, double run) {
        for (int sweep = 0; sweep < MAX_SWEEPS; sweep++) {
            boolean moved = false;
            for (int c = rows.length - 1; c > 0; c--) {
                double total = total(c, price, run);
                if (total == Double.POSITIVE_INFINITY) continue;
                for (int i = 0; i < rows[c].length; i++) if (amounts[c][i] < 0 && total / -amounts[c][i] < price[rows[c][i]] * (1 - 1e-12)) {
                    price[rows[c][i]] = total / -amounts[c][i];
                    moved = true;
                }
            }
            if (!moved) return;
        }
    }

    private double total(int column, double[] price, double run) {
        double total = column < recipes ? run * weight[column] : 0;
        effort += rows[column].length;
        for (int i = 0; i < rows[column].length; i++) if (amounts[column][i] > 0) total += price[rows[column][i]] * amounts[column][i];
        return total;
    }

    /** Whether there was nothing to do. */
    boolean unchanged() { return unchanged; }

    long[] runs() { return runs; }

    long effort() { return effort; }

    /** Tries one change. Returns false once none helps any more. */
    boolean step() {
        if (broken) return false;
        if (rebuilding > 0) return rebuild();
        for (int tries = 0; tries <= 2 * rows.length; tries++) {
            if (next == rows.length) {
                if (!better) {
                    // Everything is relative to the plan, so what hardly mattered before may do so now.
                    if (!worthwhile) return rebuild();
                    if (!weigh()) return false;
                    worthwhile = false;
                }
                better = false;
                next = 0;
            }
            effort++;
            int column = next;
            if (column == 0 || fixed.get(column) && runs[column] == 0) {
                next++;
                continue;
            }
            if (size == 0 && !fixed.get(column) && mix(column)) {
                better = worthwhile = true;
                return true;
            }
            long by;
            if (size < 3) {
                // Instead of all others, of half of them, or once more.
                long others = others(column);
                by = size == 2 ? 1 : others >> size;
                if (others == 0 || size < 2 && by <= 1) by = 0;
            } else if (fixed.get(column)) by = Long.MIN_VALUE;
            else {
                by = size == 3 ? runs[column] : size == 4 ? runs[column] / 2 : size == 5 ? runs[column] / 8 : other(column, size - 6);
                if (by < 0) by = Long.MIN_VALUE;
                else if (by > runs[column] || size > 3 && by == runs[column]) by = 0;
                else by = -by;
            }
            if (by == Long.MIN_VALUE) {
                size = 0;
                next++;
                continue;
            }
            size++;
            if (by == 0) continue;
            if (attempt(column, by)) {
                better = worthwhile = true;
                size = 0;
            }
            return true;
        }
        return false;
    }

    /** Shares what is made of a material among its recipes in the best way, if this one is the first of them. */
    private boolean mix(int column) {
        int row = -1;
        for (int i = 0; i < rows[column].length && row < 0; i++) if (amounts[column][i] < 0) row = rows[column][i];
        if (row < 0 || makers[row].length < 2) return false;
        int size = 0;
        for (int maker : makers[row]) size += batched(maker) ? batches[maker].count() : 1;
        // Every batch size of every recipe is a choice of its own.
        int count = 0;
        long made = 0, largest = 0;
        int[] chosen = new int[size];
        long[] factors = new long[size], yields = new long[size];
        double[] each = new double[size];
        for (int maker : makers[row]) if (maker != 0 && !fixed.get(maker)) {
            long yield = -amount(maker, row);
            double total = total(maker, cost, perRun);
            if (total == Double.POSITIVE_INFINITY || yield > MAX_MIXED / 2 && runs[maker] == 0) continue;
            made += runs[maker] * yield;
            for (int k = 0; k < (batched(maker) ? batches[maker].count() : 1); k++) {
                long factor = batched(maker) ? batches[maker].factor(k) : 1;
                if (k > 0 && factor * yield > MAX_MIXED / 2) continue;
                chosen[count] = maker;
                factors[count] = factor;
                yields[count] = factor * yield;
                each[count] = batched(maker) ? (total - perRun * weight[maker]) * factor + perRun * batches[maker].effort(k) : total;
                largest = Math.max(largest, yields[count++]);
            }
        }
        long need = made + Math.min(0, taken[row]);
        if (count < 2 || largest < 2 || need <= 1 || mixed[row] == need) return false;
        mixed[row] = need;
        int limit = Math.min(MAX_MIXED, MAX_MIXING / count);
        if (largest > limit / 2) return false;
        int best = 0;
        for (int i = 0; i < count; i++) if (each[i] * yields[best] < each[best] * yields[i]) best = i;
        long bulk = need <= limit ? 0 : (need - limit / 2) / yields[best];
        int rest = Math.toIntExact(need - bulk * yields[best]);
        int top = rest + (int) largest - 1;
        double[] least = new double[top + 1];
        int[] last = new int[top + 1];
        Arrays.fill(least, Double.POSITIVE_INFINITY);
        least[0] = 0;
        for (int i = 0; i < count; i++) for (int sum = (int) yields[i]; sum <= top; sum++) {
            double with = least[sum - (int) yields[i]] + each[i];
            if (with < least[sum]) {
                least[sum] = with;
                last[sum] = i;
            }
        }
        effort += (long) top * count / 16;
        int cheapest = rest;
        for (int sum = rest; sum <= top; sum++) if (least[sum] < least[cheapest]) cheapest = sum;
        // There may not be enough to make more than needed.
        for (int sum = cheapest; ; sum = rest) {
            if (least[sum] < Double.POSITIVE_INFINITY) {
                var times = new java.util.LinkedHashMap<Integer, Long>();
                for (int i = 0; i < count; i++) times.put(chosen[i], 0L);
                times.merge(chosen[best], bulk * factors[best], Long::sum);
                for (int left = sum; left > 0; left -= (int) yields[last[left]]) times.merge(chosen[last[left]], factors[last[left]], Long::sum);
                double before = score;
                changes = 0;
                boolean works = true;
                for (var part : times.entrySet()) {
                    long by = part.getValue() - runs[part.getKey()];
                    if (works && by != 0) works = change(part.getKey(), by);
                }
                if (finish(works && settle(-1), before)) return true;
            }
            if (sum == rest) return false;
        }
    }

    private boolean batched(int column) { return column < recipes && batches[column] != null; }

    /** Takes out a part of the plan and builds it anew. Returns false once that did not help for long. */
    private boolean rebuild() {
        if (rebuilding > 0 && effort > rebuilding) return false;
        if (active == null) active = java.util.stream.IntStream.range(1, rows.length).filter(c -> runs[c] > 0 && !fixed.get(c)).toArray();
        if (active.length == 0) return false;
        if (rebuilding == 0) rebuilding = effort + patience();
        effort += 16;
        int parts = 1 << random.nextInt(5);
        boolean all = random.nextInt(4) != 0;
        bias = new double[16];
        for (int i = 0; i < bias.length; i++) bias[i] = 0.6 + 0.8 * random.nextDouble();
        double before = score;
        changes = 0;
        boolean works = true;
        int column = active[random.nextInt(active.length)];
        for (int part = 0; part < parts && works; part++) {
            if (column > 0 && runs[column] > 0 && !fixed.get(column)) works = change(column, all ? -runs[column] : -((runs[column] + 1) / 2));
            // Something close, as far apart changes do not help each other.
            int row = rows[column][random.nextInt(rows[column].length)];
            int near = makers[row].length == 0 ? 0 : makers[row][random.nextInt(makers[row].length)];
            column = near == 0 || runs[near] == 0 || random.nextInt(4) == 0 ? active[random.nextInt(active.length)] : near;
        }
        works = finish(works && settle(-1), before);
        bias = null;
        if (works) {
            rebuilding = effort + patience();
            active = null;
        }
        return true;
    }

    // Small plans have been tried in all ways sooner.
    private long patience() { return Math.min(MAX_REBUILDING, 10_000L * (active == null ? 1 : active.length)) / (brief ? 8 : 1); }

    /** How often the recipe would have to run in addition to replace all others for its product. */
    private long others(int column) {
        for (int i = 0; i < rows[column].length; i++) if (amounts[column][i] < 0) {
            long made = 0;
            for (int maker : makers[rows[column][i]]) if (maker != column && !fixed.get(maker)) made += runs[maker] * -amount(maker, rows[column][i]);
            return made == 0 ? 0 : Math.max(1, made / -amounts[column][i]);
        }
        return 0;
    }

    /** As much as one batch of another recipe makes, or -1 after the last one. */
    private long other(int column, int index) {
        for (int i = 0; i < rows[column].length; i++) if (amounts[column][i] < 0) {
            int[] others = makers[rows[column][i]];
            if (index >= others.length || index >= 8) return -1;
            long theirs = Math.abs(amount(others[index], rows[column][i]));
            return others[index] == column ? 1 : theirs / gcd(theirs, -amounts[column][i]);
        }
        return -1;
    }

    private boolean orderly() {
        if (runnable == null) return true;
        effort += 16L * rows.length;
        return runnable.test(runs);
    }

    private boolean attempt(int column, long by) {
        double before = score;
        changes = 0;
        return finish(change(column, by) && settle(column), before);
    }

    /** Keeps the changes if they are good for something. */
    private boolean finish(boolean works, double before) {
        while (opened > 0) isOpen[open[--opened]] = false;
        if (works && score < before - 1e-9 && !(brief && longer > 1e-6) && orderly()) {
            unchanged = false;
            longer = 0;
            return true;
        }
        for (int i = changes - 1; i >= 0; i--) {
            runs[changed[i]] -= changedBy[i];
            for (int k = 0; k < rows[changed[i]].length; k++) taken[rows[changed[i]][k]] -= amounts[changed[i]][k] * changedBy[i];
        }
        score = before;
        longer = 0;
        return false;
    }

    /** Makes what is missing and nothing that is not needed, but leaves {@code kept} as it is. */
    private boolean settle(int kept) {
        while (opened > 0) {
            int row = open[--opened];
            isOpen[row] = false;
            while (taken[row] > stock[row]) if (!make(row, taken[row] - stock[row], kept)) return false;
            if (!trim(row, kept)) return false;
        }
        return true;
    }

    private boolean make(int row, long need, int kept) {
        int best = -1;
        long times = 0;
        double least = Double.POSITIVE_INFINITY;
        for (int maker : makers[row]) {
            if (maker == kept || maker == 0) continue;
            long yield = -amount(maker, row);
            long most = need < yield ? 1 : need / yield;
            // What cannot be made has to be there.
            for (int i = 0; i < rows[maker].length; i++) if (amounts[maker][i] > 0 && makers[rows[maker][i]].length == 0) {
                most = Math.min(most, Math.max(0, stock[rows[maker][i]] - taken[rows[maker][i]]) / amounts[maker][i]);
            }
            if (most == 0) continue;
            double each = total(maker, cost, perRun) * most + (maker < recipes && runs[maker] == 0 ? perKind : 0);
            if (bias != null) each *= bias[(maker * 0x9E3779B9) >>> 28];
            // Whatever else is missing and comes along counts as well, by what it would take otherwise.
            double use = Math.min(need, most * yield), price = cost[row];
            if (rows[maker].length > 2 && price > 0 && price < Double.POSITIVE_INFINITY) for (int i = 0; i < rows[maker].length; i++) {
                int other = rows[maker][i];
                if (amounts[maker][i] >= 0 || other == row || taken[other] <= stock[other] || cost[other] == Double.POSITIVE_INFINITY) continue;
                use += Math.min(taken[other] - stock[other], most * -amounts[maker][i]) * cost[other] / price;
            }
            each /= use;
            if (each >= least) continue;
            least = each;
            best = maker;
            times = most;
        }
        return best >= 0 && change(best, times);
    }

    /** Less of what is made although there is enough. */
    private boolean trim(int row, int kept) {
        for (int maker : makers[row]) {
            if (maker == 0 || maker == kept || runs[maker] == 0) continue;
            long less = runs[maker];
            for (int i = 0; i < rows[maker].length && less > 0; i++) if (amounts[maker][i] < 0) {
                less = Math.min(less, Math.max(0, stock[rows[maker][i]] - taken[rows[maker][i]]) / -amounts[maker][i]);
            }
            if (less > 0 && !change(maker, -less)) return false;
        }
        return true;
    }

    /** False if the change goes too far. */
    private boolean change(int column, long by) {
        if (changes == MAX_CHANGES) return false;
        for (long amount : amounts[column]) if (excessive(runs[column] + by, amount)) return false;
        changed[changes] = column;
        changedBy[changes++] = by;
        if (column < recipes) {
            double more = executions(column, runs[column] + by) - executions(column, runs[column]);
            longer += more;
            score += perRun * more;
            if (runs[column] == 0) score += perKind;
            if (runs[column] + by == 0) score -= perKind;
        }
        runs[column] += by;
        effort += 4L * rows[column].length;
        for (int i = 0; i < rows[column].length; i++) {
            int row = rows[column][i];
            long before = Math.max(0, taken[row]);
            taken[row] += amounts[column][i] * by;
            long more = Math.max(0, taken[row]) - before;
            if (more != 0) score += worth[row] * more;
            if (!isOpen[row]) {
                isOpen[row] = true;
                open[opened++] = row;
            }
        }
        return true;
    }

    private static boolean excessive(long runs, long amount) { return Math.abs(amount) > MAX_TOTAL / Math.max(1, runs); }

    private long amount(int column, int row) {
        for (int i = 0; i < rows[column].length; i++) if (rows[column][i] == row) return amounts[column][i];
        return 0;
    }

    private static long gcd(long a, long b) { return b == 0 ? a : gcd(b, a % b); }
}
