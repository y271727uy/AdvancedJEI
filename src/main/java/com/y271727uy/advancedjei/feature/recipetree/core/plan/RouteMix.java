package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.computatio.api.linear.LinearProgram;
import com.y271727uy.computatio.api.linear.LinearSolver;

import java.util.Arrays;
import java.util.List;

/**
 * Estimates how often each recipe should run when many of them compete for the same materials. The answer is only
 * a proposal. The caller rounds it and checks it with exact numbers, so an inaccurate result can cost time but
 * never produce a wrong plan.
 *
 * <p>Each row says that consumption minus production stays within {@code limit}. Column 0 is the order itself and
 * is wanted once. Among the solutions, one that leaves {@code spare} of every row unused is preferred.
 */
final class RouteMix {
    record Column(int[] rows, double[] amounts) {}

    private final LinearSolver solver;
    private final int columns;
    private final double[] limit;
    // The first answer may be any. Then the solver looks for a better one, which is optional.
    private boolean polished;
    // Steps since the last change, and those the first answer took.
    private int steps;
    private int proposed;

    RouteMix(int limits, List<Column> columns, double[] limit, double[] spare) {
        this.columns = columns.size();
        this.limit = limit.clone();
        var program = new LinearProgram();
        for (int i = 0; i < limits; i++) program.atMost(limit[i]);
        int ordered = program.exactly(1);
        int spared = program.atMost(1);
        for (int j = 0; j < columns.size(); j++) {
            var column = columns.get(j);
            if (j == 0) column = with(column, ordered, 1);
            program.column(0, column.rows(), column.amounts());
        }
        int[] rows = new int[limits + 1];
        for (int i = 0; i < limits; i++) rows[i] = i;
        rows[limits] = spared;
        double[] amounts = Arrays.copyOf(spare, limits + 1);
        amounts[limits] = 1;
        program.column(0, rows, amounts);
        solver = program.solver();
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
        solver.ban(column);
        steps = 0;
    }

    /** Continue from the last answer with less of some materials. */
    void tighten(int row, double amount) {
        // Amounts in between may exceed a double. Endless stock stays endless.
        if (limit[row] < Double.POSITIVE_INFINITY) limit[row] = Math.max(-Double.MAX_VALUE, limit[row] - amount);
        solver.limit(row, limit[row]);
        steps = 0;
    }

    /** Roughly how much was calculated so far. */
    long effort() { return solver.effort(); }

    /** A small piece of work. False once finished. */
    boolean step() {
        // Whatever follows may not take much longer than finding the first answer did.
        if (polished && steps > 4 * proposed + 200) return false;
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
