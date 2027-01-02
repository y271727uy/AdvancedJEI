package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Tries to prove that an order cannot be met, however its materials are made. Every material gets a price. If no
 * recipe makes something that is worth more than its inputs, and the order takes more than all the stock is worth, then
 * something is missing.
 *
 * <p>Any prices of the raw materials will do, and the others follow from the cheapest way to make them. Good ones are
 * found like on a market: what the cheapest ways use too much of gets dearer, and what is left over gets cheaper
 * (Lagrangian relaxation). Each round only looks at every recipe a few times, so this also works for networks that
 * are far too large for a linear program.
 *
 * <p>That part calculates with doubles. The prices it suggests are then lowered until no recipe gains anything, in
 * whole numbers, so a proof is certain. Without one, nothing is known.
 */
final class ShortageProof {
    /** Each input takes {@code amounts[i]} of any mixture of {@code options[i]}. */
    record Process(int output, long yield, int[][] options, long[] amounts) {}

    // Roughly how many inputs to look at, which takes some 50 milliseconds.
    private static final long MAX_WORK = 10_000_000L;
    static final int MAX_ROUNDS = 200;
    private static final int MAX_SWEEPS = 64;
    private static final int MAX_CHECKS = 8;
    private static final int PRICE_BITS = 40;
    // For what cannot be made from raw materials at all.
    private static final BigInteger PRICELESS = BigInteger.ONE.shiftLeft(4096);

    private final List<Process> processes;
    private final Process order;
    private final BigInteger times;
    private final BigInteger[] stock;
    private final double[] stocked;
    private final boolean[] raw;
    private final double[] base;
    private final double[] price;
    // The cheapest process for each material.
    private final int[] choice;
    private long work;

    /** {@code processes} should be sorted such that most of them come before those which make their inputs. */
    ShortageProof(List<Process> processes, Process order, BigInteger times, BigInteger[] stock) {
        this.processes = processes;
        this.order = order;
        this.times = times;
        this.stock = stock;
        stocked = Arrays.stream(stock).mapToDouble(BigInteger::doubleValue).toArray();
        raw = new boolean[stock.length];
        Arrays.fill(raw, true);
        for (var process : processes) raw[process.output] = false;
        base = new double[stock.length];
        price = new double[stock.length];
        choice = new int[stock.length];
    }

    /** With a single round, only tries equal prices, which takes next to no time. */
    boolean find(int rounds) {
        for (int id = 0; id < base.length; id++) base[id] = raw[id] && stock[id].signum() > 0 ? 1 : Double.POSITIVE_INFINITY;
        if (!sweep()) return false;
        // Stock that can only be made from itself, like blocks and ingots without any ore.
        boolean more = false;
        for (int id = 0; id < base.length; id++) if (stock[id].signum() > 0 && price[id] == Double.POSITIVE_INFINITY) {
            base[id] = 1;
            more = true;
        }
        if (more && !sweep()) return false;
        int checks = 0;
        for (int round = 0; round < rounds; round++) {
            double wanted = cost(order, price) * times.doubleValue(), worth = 0;
            for (int id = 0; id < stocked.length; id++) if (stocked[id] > 0) worth += price[id] * stocked[id];
            if (!Double.isFinite(wanted) || !Double.isFinite(worth)) return false;
            if (wanted > worth * (1 - 1e-9) && certain()) return true;
            if (wanted > worth * (1 - 1e-9) && ++checks == MAX_CHECKS || work > MAX_WORK || round + 1 == rounds) return false;
            adjust(0.5 / (1 + round / 20.0));
            if (!sweep()) return false;
        }
        return false;
    }

    /** Derives all prices from those of the raw materials. False if they would sink forever. */
    private boolean sweep() {
        System.arraycopy(base, 0, price, 0, price.length);
        Arrays.fill(choice, -1);
        for (int sweep = 0; sweep < MAX_SWEEPS; sweep++) {
            boolean changed = false;
            for (int p = processes.size() - 1; p >= 0; p--) {
                var process = processes.get(p);
                double cost = cost(process, price) / process.yield;
                if (cost >= price[process.output] * (1 - 1e-12)) continue;
                price[process.output] = cost;
                choice[process.output] = p;
                changed = true;
            }
            if (!changed) return true;
        }
        return false;
    }

    private double cost(Process process, double[] price) {
        double total = 0;
        for (int i = 0; i < process.options.length; i++) {
            total += price[cheapest(process.options[i], price)] * process.amounts[i];
            work += process.options[i].length;
        }
        return total;
    }

    private static int cheapest(int[] options, double[] price) {
        int best = options[0];
        for (int option : options) if (price[option] < price[best]) best = option;
        return best;
    }

    /** Changes the prices of raw materials by how much of them the cheapest ways take. */
    private void adjust(double pace) {
        double[] demand = new double[price.length];
        take(order, times.doubleValue(), demand);
        for (int output : consumersFirst()) {
            double left = demand[output] - stocked[output];
            if (left > 0) take(processes.get(choice[output]), left / processes.get(choice[output]).yield, demand);
        }
        double dearest = 0;
        for (int id = 0; id < base.length; id++) if (base[id] < Double.POSITIVE_INFINITY) {
            base[id] *= Math.exp(pace * Math.max(-1, Math.min(1, demand[id] / stocked[id] - 1)));
            dearest = Math.max(dearest, base[id]);
        }
        for (int id = 0; id < base.length; id++) base[id] /= dearest;
    }

    private void take(Process process, double executions, double[] demand) {
        for (int i = 0; i < process.options.length; i++) {
            demand[cheapest(process.options[i], price)] += executions * process.amounts[i];
        }
    }

    /** What the cheapest ways make, each before its own inputs. */
    private List<Integer> consumersFirst() {
        var result = new ArrayList<Integer>();
        var seen = new boolean[price.length];
        var path = new ArrayDeque<int[]>();
        // Entries are a process, or -1 for the order, and the next input to look at.
        path.push(new int[]{-1, 0});
        while (!path.isEmpty()) {
            int[] top = path.peek();
            var process = top[0] < 0 ? order : processes.get(top[0]);
            if (top[1] == process.options.length) {
                path.pop();
                if (top[0] >= 0) result.add(process.output);
                continue;
            }
            int input = cheapest(process.options[top[1]++], price);
            if (seen[input] || choice[input] < 0) continue;
            seen[input] = true;
            path.push(new int[]{choice[input], 0});
        }
        java.util.Collections.reverse(result);
        return result;
    }

    /** Repeats the calculation in whole numbers. Only this decides. */
    private boolean certain() {
        var worth = new BigInteger[base.length];
        for (int id = 0; id < worth.length; id++) {
            worth[id] = base[id] == Double.POSITIVE_INFINITY ? PRICELESS
                : new BigDecimal(Math.rint(Math.scalb(base[id], PRICE_BITS))).toBigInteger();
        }
        boolean changed = true;
        for (int sweep = 0; changed; sweep++) {
            // Around a loop that gains something, prices sink forever.
            if (sweep == MAX_SWEEPS) return false;
            changed = false;
            for (int p = processes.size() - 1; p >= 0; p--) {
                var process = processes.get(p);
                var most = cost(process, worth).divide(BigInteger.valueOf(process.yield));
                if (worth[process.output].compareTo(most) <= 0) continue;
                worth[process.output] = most;
                changed = true;
            }
        }
        var total = BigInteger.ZERO;
        for (int id = 0; id < worth.length; id++) if (stock[id].signum() > 0) total = total.add(worth[id].multiply(stock[id]));
        return cost(order, worth).multiply(times).compareTo(total) > 0;
    }

    private static BigInteger cost(Process process, BigInteger[] worth) {
        var total = BigInteger.ZERO;
        for (int i = 0; i < process.options.length; i++) {
            var least = worth[process.options[i][0]];
            for (int option : process.options[i]) least = least.min(worth[option]);
            total = total.add(least.multiply(BigInteger.valueOf(process.amounts[i])));
        }
        return total;
    }
}
