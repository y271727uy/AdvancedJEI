package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Estimates how often each recipe should run when many of them compete for the same materials: a linear program
 * solved by the revised simplex method in plain doubles. The answer is only a proposal. The caller rounds it and
 * checks it with exact numbers, so an inaccurate result can cost time but never produce a wrong plan.
 *
 * <p>Each row says that consumption minus production stays within {@code limit}. Column 0 is the order itself and
 * is wanted once. Among the solutions, one that leaves {@code spare} of every row unused is preferred.
 *
 * <p>A recipe touches only a few materials, so just the original numbers and a sparse factorization of the current
 * basis are kept. The latter is rebuilt regularly, which keeps large books fast and rounding errors small.
 */
final class RouteMix {
    record Column(int[] rows, double[] amounts) {}

    private static final double EPSILON = 1e-9;
    private static final double SMALLEST_PIVOT = 1e-7;
    private static final double TINY = 1e-14;
    // Rows may be overdrawn by this much while solving. The offsets below are larger.
    private static final double SLACK = 1e-8;
    private static final int UPDATES = 64;

    private enum Phase { PROPOSE, EVICT, POLISH, REPAIR, DONE }

    // Variables are the columns, then the spare share, then the unused rest of each row.
    private final int spareColumn;
    private final int variables;
    private final int limits;
    private final int rows;
    private final int[][] rowsOf;
    private final double[][] amountsOf;
    private final double[] columnScale;
    private final double[] size;
    private final double[] weight;
    private final double[] rowScale;
    private final double[] real;
    private final double[] offset;
    private final boolean[] banned;
    private double[] bound;

    // The basic variable of each row, its value, and the row of each basic variable or -1.
    private final int[] basic;
    private double[] value;
    private final int[] rowOf;
    private final Basis basis;
    private Phase phase = Phase.PROPOSE;
    private int pivots;
    // Pivots at the start of the current task, and those the proposal took.
    private int begun;
    private int proposed;
    private int unusable = -1;
    private int repairs;
    private double[] answer;

    RouteMix(int limits, List<Column> columns, double[] limit, double[] spare) {
        this.limits = limits;
        rows = limits + 2;
        spareColumn = columns.size();
        variables = spareColumn + 1;
        rowsOf = new int[variables][];
        amountsOf = new double[variables][];
        for (int j = 0; j < spareColumn; j++) merge(j, columns.get(j));
        columnScale = new double[variables];
        rowScale = scale();
        banned = new boolean[spareColumn];

        // The order is wanted once, no more.
        int last = rowsOf[0].length;
        rowsOf[0] = Arrays.copyOf(rowsOf[0], last + 1);
        amountsOf[0] = Arrays.copyOf(amountsOf[0], last + 1);
        rowsOf[0][last] = limits;
        amountsOf[0][last] = columnScale[0];
        int count = 0;
        int[] at = new int[rows];
        double[] amounts = new double[rows];
        for (int i = 0; i < limits; i++) if (spare[i] > 0) {
            at[count] = i;
            amounts[count++] = spare[i] * rowScale[i];
        }
        at[count] = limits + 1;
        amounts[count++] = 1;
        rowsOf[spareColumn] = Arrays.copyOf(at, count);
        amountsOf[spareColumn] = Arrays.copyOf(amounts, count);

        size = new double[variables];
        for (int j = 0; j < variables; j++) {
            double sum = 1;
            for (double amount : amountsOf[j]) sum += amount * amount;
            size[j] = Math.sqrt(sum);
        }
        // Tiny offsets keep the many empty materials from stalling the search. They are removed at the end.
        var random = new Random(1);
        real = new double[rows];
        offset = new double[rows];
        for (int i = 0; i < rows; i++) {
            real[i] = i < limits ? limit[i] * rowScale[i] : 1;
            if (i < limits) offset[i] = 1e-6 * (1 + random.nextDouble()) * Math.max(1, Math.min(real[i], 1000));
        }
        bound = relaxed();
        weight = new double[variables];
        weight[0] = 1;
        basic = new int[rows];
        rowOf = new int[variables + rows];
        Arrays.fill(rowOf, -1);
        for (int i = 0; i < rows; i++) {
            basic[i] = variables + i;
            rowOf[variables + i] = i;
        }
        value = bound.clone();
        basis = new Basis();
        basis.rebuild();
    }

    private double[] relaxed() {
        double[] relaxed = real.clone();
        for (int i = 0; i < rows; i++) relaxed[i] += offset[i];
        return relaxed;
    }

    /** Continue from the last answer without this column. */
    void ban(int column) {
        banned[column] = true;
        Arrays.fill(weight, 0);
        for (int j = 0; j < spareColumn; j++) if (banned[j]) weight[j] = -1;
        bound = relaxed();
        resume(Phase.EVICT);
    }

    /** Continue from the last answer with less of some materials. */
    void tighten(int row, double amount) {
        real[row] -= amount * rowScale[row];
        bound = real;
        resume(Phase.REPAIR);
    }

    private void resume(Phase next) {
        answer = null;
        begun = pivots;
        unusable = -1;
        repairs = 0;
        phase = refresh() ? next : Phase.DONE;
    }

    /** Roughly how much was calculated so far. */
    long effort() { return (long) pivots * (rows + variables); }

    // A recipe may use and return the same material.
    private void merge(int column, Column source) {
        int[] at = new int[source.rows().length];
        double[] amounts = new double[at.length];
        int count = 0;
        for (int k = 0; k < at.length; k++) {
            int known = 0;
            while (known < count && at[known] != source.rows()[k]) known++;
            at[known] = source.rows()[k];
            amounts[known] += source.amounts()[k];
            if (known == count) count++;
        }
        int kept = 0;
        for (int k = 0; k < count; k++) if (amounts[k] != 0) {
            at[kept] = at[k];
            amounts[kept++] = amounts[k];
        }
        rowsOf[column] = Arrays.copyOf(at, kept);
        amountsOf[column] = Arrays.copyOf(amounts, kept);
    }

    // Amounts grow with depth, so bring rows and columns to a similar size. Powers of two change no digits.
    private double[] scale() {
        double[] rowScale = new double[limits];
        Arrays.fill(rowScale, 1);
        Arrays.fill(columnScale, 1);
        for (int pass = 0; pass < 6; pass++) {
            double[] low = new double[limits], high = new double[limits];
            Arrays.fill(low, Double.MAX_VALUE);
            for (int j = 0; j < spareColumn; j++) for (int k = 0; k < rowsOf[j].length; k++) {
                double each = Math.abs(amountsOf[j][k]) * columnScale[j];
                int row = rowsOf[j][k];
                low[row] = Math.min(low[row], each);
                high[row] = Math.max(high[row], each);
            }
            for (int i = 0; i < limits; i++) if (high[i] > 0) rowScale[i] = power(low[i] * high[i]);
            for (int j = 0; j < spareColumn; j++) {
                double least = Double.MAX_VALUE, most = 0;
                for (int k = 0; k < rowsOf[j].length; k++) {
                    double each = Math.abs(amountsOf[j][k]) * rowScale[rowsOf[j][k]];
                    least = Math.min(least, each);
                    most = Math.max(most, each);
                }
                if (most > 0) columnScale[j] = power(least * most);
            }
        }
        for (int j = 0; j < spareColumn; j++) for (int k = 0; k < rowsOf[j].length; k++) {
            amountsOf[j][k] *= columnScale[j] * rowScale[rowsOf[j][k]];
        }
        return rowScale;
    }

    private static double power(double square) { return Math.scalb(1.0, (int) -Math.rint(Math.log(square) / Math.log(4))); }

    /** One pivot. False once finished. */
    boolean step() {
        if (phase == Phase.DONE) return false;
        if (++pivots - begun > 3 * (rows + variables) + 1000) return stop();
        if (basis.updates == UPDATES && !refresh()) return stop();
        if (phase == Phase.REPAIR) return repair();

        double[] prices = prices();
        int entering = -1;
        double best = 0;
        for (int j = 0; j < rowOf.length; j++) {
            if (rowOf[j] >= 0 || fixed(j)) continue;
            double gain = gain(j, prices);
            if (gain <= EPSILON) continue;
            double score = j < variables ? gain / size[j] : gain;
            if (score > best) {
                best = score;
                entering = j;
            }
        }
        // Polishing is optional, so it may not take much longer than finding the proposal did.
        if (phase == Phase.POLISH && pivots - begun > 2 * proposed + 200) entering = -1;
        if (entering < 0) return advance();

        double[] change = column(entering);
        basis.solve(change);
        // Among the rows that run out first, give or take a little, divide by the largest entry.
        double nearest = Double.MAX_VALUE;
        for (int i = 0; i < rows; i++) {
            if (change[i] > SMALLEST_PIVOT) nearest = Math.min(nearest, (Math.max(0, value[i]) + SLACK) / change[i]);
        }
        int leaving = -1;
        for (int i = 0; i < rows; i++) {
            if (change[i] > SMALLEST_PIVOT && Math.max(0, value[i]) / change[i] <= nearest
                && (leaving < 0 || change[i] > change[leaving])) leaving = i;
        }
        if (leaving < 0) return stop();
        replace(leaving, entering, change, Math.max(0, value[leaving]) / change[leaving]);
        return true;
    }

    private boolean advance() {
        // Decide on fresh numbers only.
        if (basis.updates > 0) return refresh() || stop();
        if (phase == Phase.PROPOSE) {
            if (ordered() < 1 - 1e-6) return stop();
            // Good enough if the rest fails.
            answer = values();
            proposed = pivots;
            polish();
        } else if (phase == Phase.EVICT) {
            for (int j = 0; j < spareColumn; j++) if (banned[j] && rowOf[j] >= 0 && value[rowOf[j]] > 1e-7) return stop();
            answer = values();
            polish();
        } else {
            answer = values();
            bound = real;
            phase = Phase.REPAIR;
            return refresh() || stop();
        }
        return true;
    }

    private void polish() {
        // Now keep the order complete, and prefer spare material and short routes.
        double total = 1;
        for (int i = 0; i < rows; i++) if (basic[i] < spareColumn) total += Math.abs(value[i]);
        Arrays.fill(weight, -0.01 / total);
        weight[0] = 100 * columnScale[0];
        weight[spareColumn] = 1;
        for (int j = 0; j < spareColumn; j++) if (banned[j]) weight[j] = -1000;
        phase = Phase.POLISH;
    }

    // Once the order fits, nothing may make it smaller again. Spare material is of no interest before that.
    private boolean fixed(int variable) {
        if (variable < spareColumn && banned[variable]) return true;
        return phase == Phase.PROPOSE ? variable == spareColumn : variable == variables + limits;
    }

    // Dual simplex: fixes values which went negative when the offsets were removed.
    private boolean repair() {
        // Large networks may need about one pivot per row. Many more mean that it goes round in circles.
        if (++repairs > 3 * rows + 1000) return stop();
        int leaving = -1;
        for (int i = 0; i < rows; i++) if (value[i] < -SLACK && (leaving < 0 || value[i] < value[leaving])) leaving = i;
        if (leaving < 0) {
            if (basis.updates > 0) return refresh() || stop();
            if (ordered() > 1 - 1e-6) answer = values();
            return stop();
        }
        double[] row = new double[rows];
        row[leaving] = 1;
        basis.solveTransposed(row);
        double[] prices = prices();
        int entering = -1;
        // As above: the largest entry among those that are about equally good.
        double nearest = Double.MAX_VALUE, bestCell = 0;
        double[] cells = new double[rowOf.length], costs = new double[rowOf.length];
        for (int j = 0; j < rowOf.length; j++) {
            if (rowOf[j] >= 0 || fixed(j) || j == unusable) continue;
            cells[j] = -dot(j, row);
            if (cells[j] <= SMALLEST_PIVOT) continue;
            costs[j] = Math.max(0, -gain(j, prices));
            nearest = Math.min(nearest, (costs[j] + EPSILON) / cells[j]);
        }
        for (int j = 0; j < cells.length; j++) {
            if (cells[j] > SMALLEST_PIVOT && cells[j] > bestCell && costs[j] / cells[j] <= nearest) {
                bestCell = cells[j];
                entering = j;
            }
        }
        if (entering < 0) return stop();
        double[] change = column(entering);
        basis.solve(change);
        if (Math.abs(change[leaving]) < SMALLEST_PIVOT) {
            // Rounding errors made it look usable. Try once more with fresh numbers, then without it.
            if (basis.updates > 0) return refresh() || stop();
            if (unusable >= 0) return stop();
            unusable = entering;
            return true;
        }
        unusable = -1;
        replace(leaving, entering, change, value[leaving] / change[leaving]);
        return true;
    }

    private boolean stop() {
        phase = Phase.DONE;
        return false;
    }

    private void replace(int leaving, int entering, double[] change, double amount) {
        for (int i = 0; i < rows; i++) if (change[i] != 0) value[i] -= amount * change[i];
        value[leaving] = amount;
        rowOf[basic[leaving]] = -1;
        basic[leaving] = entering;
        rowOf[entering] = leaving;
        basis.update(leaving, change);
    }

    // Start again from the original numbers, dropping accumulated errors.
    private boolean refresh() {
        if (!basis.rebuild()) return false;
        value = bound.clone();
        basis.solve(value);
        return true;
    }

    private double[] prices() {
        double[] prices = new double[rows];
        for (int i = 0; i < rows; i++) if (basic[i] < variables) prices[i] = weight[basic[i]];
        basis.solveTransposed(prices);
        return prices;
    }

    private double gain(int variable, double[] prices) {
        return (variable < variables ? weight[variable] : 0) - dot(variable, prices);
    }

    private double dot(int variable, double[] by) {
        if (variable >= variables) return by[variable - variables];
        int[] at = rowsOf[variable];
        double[] amounts = amountsOf[variable];
        double sum = 0;
        for (int k = 0; k < at.length; k++) sum += amounts[k] * by[at[k]];
        return sum;
    }

    private double[] column(int variable) {
        double[] column = new double[rows];
        if (variable >= variables) column[variable - variables] = 1;
        else for (int k = 0; k < rowsOf[variable].length; k++) column[rowsOf[variable][k]] = amountsOf[variable][k];
        return column;
    }

    private double ordered() { return rowOf[0] < 0 ? 0 : value[rowOf[0]] * columnScale[0]; }

    private double[] values() {
        double[] values = new double[spareColumn];
        for (int j = 0; j < spareColumn; j++) if (rowOf[j] >= 0 && !banned[j]) values[j] = Math.max(0, value[rowOf[j]] * columnScale[j]);
        return values;
    }

    /** How often to use each column per order, or null without a usable answer. */
    double[] answer() { return answer; }

    /** The basic columns as sparse triangular factors, followed by one update per pivot since. */
    private final class Basis {
        // Elimination order as rows. Step k uses lower[k] below and upper[k] above its diagonal.
        private final int[] order = new int[rows];
        private final int[][] lowerRows = new int[rows][];
        private final double[][] lower = new double[rows][];
        private final int[][] upperRows = new int[rows][];
        private final double[][] upper = new double[rows][];
        private final double[] diagonal = new double[rows];
        private final int[] updateRow = new int[UPDATES];
        private final int[][] updateRows = new int[UPDATES][];
        private final double[][] update = new double[UPDATES][];
        private final double[] updatePivot = new double[UPDATES];
        private int updates;

        private final int[] step = new int[rows];
        private final double[] work = new double[rows];
        private final int[] list = new int[rows];
        private int done;

        /** Columns which depend on others are replaced by the unused rest of a row. False if even that fails. */
        boolean rebuild() {
            updates = 0;
            done = 0;
            Arrays.fill(step, -1);
            int[] columns = basic.clone();
            for (int variable : columns) rowOf[variable] = -1;
            int count = 0;
            for (int variable : columns) {
                if (variable >= variables) eliminated(variable - variables, 1, new int[0], new double[0], new int[0], new double[0], variable);
                else columns[count++] = variable;
            }
            // Most columns can be put in triangular order: take those with a single open row while there are any.
            int[] open = new int[count];
            int[] rowCount = new int[rows];
            int[] start = new int[rows + 1];
            for (int c = 0; c < count; c++) for (int row : rowsOf[columns[c]]) if (step[row] < 0) {
                open[c]++;
                rowCount[row]++;
            }
            for (int i = 0; i < rows; i++) start[i + 1] = start[i] + rowCount[i];
            int[] users = new int[start[rows]];
            int[] fill = start.clone();
            for (int c = 0; c < count; c++) for (int row : rowsOf[columns[c]]) if (step[row] < 0) users[fill[row]++] = c;
            int[] queue = new int[count];
            boolean[] taken = new boolean[count];
            int head = 0, tail = 0;
            for (int c = 0; c < count; c++) if (open[c] == 1) queue[tail++] = c;
            while (head < tail) {
                int c = queue[head++];
                if (open[c] != 1) continue;
                int pivot = -1;
                for (int row : rowsOf[columns[c]]) if (step[row] < 0) pivot = row;
                if (!eliminate(columns[c], pivot, rowCount)) continue;
                taken[c] = true;
                for (int k = start[pivot]; k < start[pivot + 1]; k++) {
                    int other = users[k];
                    if (!taken[other] && --open[other] == 1) queue[tail++] = other;
                }
            }
            // The rest is a small dense core. Short columns first keeps it sparse.
            long[] rest = new long[count];
            int left = 0;
            for (int c = 0; c < count; c++) if (!taken[c]) {
                for (int row : rowsOf[columns[c]]) if (step[row] >= 0) rowCount[row] = 0;
                rest[left++] = (long) open[c] << 32 | c;
            }
            Arrays.sort(rest, 0, left);
            for (int k = 0; k < left; k++) eliminate(columns[(int) rest[k]], -1, rowCount);
            for (int i = 0; i < rows; i++) {
                if (step[i] < 0) eliminated(i, 1, new int[0], new double[0], new int[0], new double[0], variables + i);
            }
            return done == rows;
        }

        private boolean eliminate(int variable, int pivot, int[] rowCount) {
            int[] at = rowsOf[variable];
            for (int k = 0; k < at.length; k++) work[at[k]] = amountsOf[variable][k];
            int count;
            if (pivot >= 0) {
                count = at.length;
                System.arraycopy(at, 0, list, 0, count);
            } else {
                for (int k = 0; k < done; k++) {
                    if (lower[k].length == 0) continue;
                    double by = work[order[k]];
                    if (by == 0) continue;
                    for (int e = 0; e < lower[k].length; e++) work[lowerRows[k][e]] -= by * lower[k][e];
                }
                count = 0;
                double largest = 0;
                for (int i = 0; i < rows; i++) {
                    if (Math.abs(work[i]) < TINY) {
                        work[i] = 0;
                        continue;
                    }
                    list[count++] = i;
                    if (step[i] < 0) largest = Math.max(largest, Math.abs(work[i]));
                }
                // Any large enough entry will do, so choose the row used least.
                for (int k = 0; k < count; k++) {
                    int row = list[k];
                    if (step[row] < 0 && Math.abs(work[row]) >= 0.1 * largest
                        && (pivot < 0 || rowCount[row] < rowCount[pivot])) pivot = row;
                }
            }
            if (pivot < 0 || Math.abs(work[pivot]) < 1e-11) {
                for (int k = 0; k < count; k++) work[list[k]] = 0;
                return false;
            }
            int above = 0;
            for (int k = 0; k < count; k++) if (step[list[k]] >= 0) above++;
            int[] upRows = new int[above], downRows = new int[count - above - 1];
            double[] up = new double[above], down = new double[downRows.length];
            double by = work[pivot];
            int u = 0, d = 0;
            for (int k = 0; k < count; k++) {
                int row = list[k];
                if (step[row] >= 0) {
                    upRows[u] = row;
                    up[u++] = work[row];
                } else if (row != pivot) {
                    downRows[d] = row;
                    down[d++] = work[row] / by;
                }
                work[row] = 0;
            }
            eliminated(pivot, by, downRows, down, upRows, up, variable);
            return true;
        }

        private void eliminated(int row, double by, int[] downRows, double[] down, int[] upRows, double[] up, int variable) {
            order[done] = row;
            diagonal[done] = by;
            lowerRows[done] = downRows;
            lower[done] = down;
            upperRows[done] = upRows;
            upper[done] = up;
            step[row] = done++;
            // A basic variable belongs to the row it was eliminated with.
            basic[row] = variable;
            rowOf[variable] = row;
        }

        void update(int row, double[] change) {
            int count = 0;
            for (int i = 0; i < rows; i++) if (i != row && Math.abs(change[i]) > TINY) list[count++] = i;
            int[] at = Arrays.copyOf(list, count);
            double[] amounts = new double[count];
            for (int k = 0; k < count; k++) amounts[k] = change[at[k]];
            updateRow[updates] = row;
            updateRows[updates] = at;
            update[updates] = amounts;
            updatePivot[updates++] = change[row];
        }

        /** Replace a combination of rows by the amounts of the basic variables that yield it. */
        void solve(double[] x) {
            for (int k = 0; k < rows; k++) {
                double by = x[order[k]];
                if (by != 0) for (int e = 0; e < lower[k].length; e++) x[lowerRows[k][e]] -= by * lower[k][e];
            }
            for (int k = rows - 1; k >= 0; k--) {
                double by = x[order[k]];
                if (by == 0) continue;
                x[order[k]] = by /= diagonal[k];
                for (int e = 0; e < upper[k].length; e++) x[upperRows[k][e]] -= by * upper[k][e];
            }
            for (int k = 0; k < updates; k++) {
                double by = x[updateRow[k]];
                if (by == 0) continue;
                x[updateRow[k]] = by /= updatePivot[k];
                for (int e = 0; e < update[k].length; e++) x[updateRows[k][e]] -= by * update[k][e];
            }
        }

        /** Replace values of the basic variables by the row prices that explain them. */
        void solveTransposed(double[] x) {
            for (int k = updates - 1; k >= 0; k--) {
                double sum = x[updateRow[k]];
                for (int e = 0; e < update[k].length; e++) sum -= update[k][e] * x[updateRows[k][e]];
                x[updateRow[k]] = sum / updatePivot[k];
            }
            for (int k = 0; k < rows; k++) {
                double sum = x[order[k]];
                for (int e = 0; e < upper[k].length; e++) sum -= upper[k][e] * x[upperRows[k][e]];
                x[order[k]] = sum / diagonal[k];
            }
            for (int k = rows - 1; k >= 0; k--) {
                double sum = x[order[k]];
                for (int e = 0; e < lower[k].length; e++) sum -= lower[k][e] * x[lowerRows[k][e]];
                x[order[k]] = sum;
            }
        }
    }
}
