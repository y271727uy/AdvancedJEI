package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.computatio.api.linear.LinearProgram;
import com.y271727uy.computatio.api.linear.LinearSolver;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Random;

/**
 * Estimates how often each recipe should run when many of them compete for the same materials. The answer is only
 * a proposal. The caller rounds it and checks it with exact numbers, so an inaccurate result can cost time but
 * never produce a wrong plan.
 *
 * <p>Each row says that consumption minus production stays within {@code limit}. Column 0 is the order itself and
 * is wanted once. Among the solutions, one that leaves {@code spare} of every row unused is preferred.
 *
 * <p>Nothing in between is in stock as a rule, so most limits are zero, and the solver can go round in circles among
 * choices that are all equally good. If it takes suspiciously long, it starts over with limits that are raised by tiny
 * amounts, all different (Charnes 1952).
 */
final class RouteMix {
    record Column(int[] rows, double[] amounts) {}

    // How much the limits are raised at most, as part of what passes through the row.
    private static final double LOOSE = 1e-6;
    private static final int MAX_ROUNDS = 256;
    private static final double MOST = 1e100;

    private LinearSolver solver;
    private final int columns;
    private final List<Column> mix;
    private final double[] limit;
    private final double[] spare;
    private final BitSet banned = new BitSet();
    // What was added to each limit, or null before that was necessary.
    private double[] extra;
    private long spent;
    // The first answer may be any. Then the solver looks for a better one, which is optional.
    private boolean polished;
    // Steps since the last change, and those the first answer took.
    private int steps;
    private int proposed;

    RouteMix(int limits, List<Column> columns, double[] limit, double[] spare) {
        this.columns = columns.size();
        mix = List.copyOf(columns);
        this.limit = Arrays.copyOf(limit, limits);
        this.spare = spare.clone();
        solver = build();
    }

    private LinearSolver build() {
        int limits = limit.length;
        var program = new LinearProgram();
        for (int i = 0; i < limits; i++) program.atMost(raised(i));
        int ordered = program.exactly(1);
        int spared = program.atMost(1);
        for (int j = 0; j < columns; j++) {
            var column = mix.get(j);
            if (j == 0) column = with(column, ordered, 1);
            program.column(0, column.rows(), column.amounts());
        }
        int[] rows = new int[limits + 1];
        for (int i = 0; i < limits; i++) rows[i] = i;
        rows[limits] = spared;
        double[] amounts = Arrays.copyOf(spare, limits + 1);
        amounts[limits] = 1;
        program.column(0, rows, amounts);
        var result = program.solver();
        for (int j = banned.nextSetBit(0); j >= 0; j = banned.nextSetBit(j + 1)) result.ban(j);
        return result;
    }

    private double raised(int row) { return extra == null ? limit[row] : limit[row] + extra[row]; }

    private void loosen() {
        var random = new Random(columns);
        extra = turnover();
        for (int i = 0; i < extra.length; i++) extra[i] *= LOOSE * (0.5 + random.nextDouble() / 2);
        spent += solver.effort();
        solver = build();
        steps = 0;
    }

    /** Roughly how much of each row one order takes if all its producers share the work and nothing is in stock. */
    private double[] turnover() {
        int[] makers = new int[limit.length];
        for (var column : mix) for (int k = 0; k < column.rows().length; k++) if (column.amounts()[k] < 0) makers[column.rows()[k]]++;
        double[] taken = new double[limit.length];
        for (int round = 0; round < MAX_ROUNDS; round++) {
            double[] next = new double[taken.length];
            for (int j = 0; j < columns; j++) {
                var column = mix.get(j);
                double times = j == 0 ? 1 : 0;
                for (int k = 0; k < column.rows().length; k++) if (column.amounts()[k] < 0) {
                    int row = column.rows()[k];
                    times = Math.max(times, taken[row] / makers[row] / -column.amounts()[k]);
                }
                for (int k = 0; k < column.rows().length; k++) if (column.amounts()[k] > 0) {
                    next[column.rows()[k]] = Math.min(MOST, next[column.rows()[k]] + times * column.amounts()[k]);
                }
            }
            boolean same = true;
            for (int i = 0; i < next.length && same; i++) same = Math.abs(next[i] - taken[i]) <= 0.01 * next[i];
            taken = next;
            if (same) break;
        }
        return taken;
    }

    private static Column with(Column column, int row, double amount) {
        int count = column.rows().length;
        int[] rows = Arrays.copyOf(column.rows(), count + 1);
        double[] amounts = Arrays.copyOf(column.amounts(), count + 1);
        rows[count] = row;
        amounts[count] = amount;
        return new Column(rows, amounts);
    }

    /** Continue from the last answer without this column. */
    void ban(int column) {
        banned.set(column);
        solver.ban(column);
        steps = 0;
    }

    /** Start over without these columns, but with any others that were banned. */
    void banOnly(BitSet columns) {
        banned.clear();
        banned.or(columns);
        spent += solver.effort();
        solver = build();
        polished = false;
        steps = 0;
    }

    BitSet banned() { return (BitSet) banned.clone(); }

    /** Continue from the last answer with less of some materials. */
    void tighten(int row, double amount) {
        // Amounts in between may exceed a double. Endless stock stays endless.
        if (limit[row] < Double.POSITIVE_INFINITY) limit[row] = Math.max(-Double.MAX_VALUE, limit[row] - amount);
        solver.limit(row, raised(row));
        steps = 0;
    }

    /** Roughly how much was calculated so far. */
    long effort() { return spent + solver.effort(); }

    /** A small piece of work. False once finished. */
    boolean step() {
        // Whatever follows may not take much longer than finding the first answer did.
        if (polished && steps > 4 * proposed + 200) return false;
        // Those which work out take far fewer steps than there are rows and columns.
        if (!polished && extra == null && steps > 2 * (limit.length + columns) + 200) loosen();
        steps++;
        if (solver.step()) return true;
        if (polished || !solver.hasValues()) return false;
        // Now prefer spare material and short routes.
        double total = 1;
        for (double value : answer()) total += value;
        double[] worth = new double[columns + 1];
        Arrays.fill(worth, -0.01 / total);
        worth[0] = 0;
        worth[columns] = 1;
        solver.worth(worth);
        proposed = steps;
        steps = 0;
        polished = true;
        return true;
    }

    /** How often to use each column per order, or null without a usable answer. */
    double[] answer() { return solver.hasValues() ? Arrays.copyOf(solver.values(), columns) : null; }
}
