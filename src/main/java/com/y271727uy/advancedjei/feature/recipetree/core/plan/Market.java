package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Estimates how to share the work between recipes in networks that are too large for a linear program. Every material
 * has a price. Recipes for the same thing share the work, and the cheaper ones get more of it. What there is too little
 * of gets dearer, until everything is used as much as it is in stock. Each round only looks at every recipe once.
 *
 * <p>The answer is only a proposal, and may be off by a little. Shares change smoothly with the prices, unlike with
 * {@link ShortageProof} where only the cheapest recipe counts, which is why it settles at all.
 */
final class Market {
    private static final long MAX_WORK = 2_000_000L;
    private static final double CLOSE = 1e-9;
    private static final double MAX_KEENNESS = 64;
    private static final int PATIENCE = 12;
    private static final int STAGES = 32;
    private static final double MAX_AMOUNT = 1L << 44;

    private final List<ShortageProof.Process> processes;
    private final double times;
    private final double[] stock;
    // Recipes for each material, in an order where everything comes before what it is made from. Without loops.
    private final int[][] makers;
    private final List<Integer> sorted = new ArrayList<>();
    private final double[] base;
    private final double[] price;
    private final double[] demand;
    // What is decided already, in whole numbers, and what that takes. Everything before {@code next} is.
    private final long[] whole;
    private final long[][][] chosen;
    private final double[] decided;
    private int next;
    private final double[] part;
    private final double[][][] taken;
    // How much recipes that cost less are preferred.
    private double keenness = 2;
    private long work;

    /** The last process is the order. */
    Market(List<ShortageProof.Process> processes, double times, double[] stock) {
        this.processes = processes;
        this.times = times;
        this.stock = stock;
        int count = processes.size();
        base = new double[stock.length];
        price = new double[stock.length];
        demand = new double[stock.length];
        whole = new long[count];
        chosen = new long[count][][];
        decided = new double[stock.length];
        part = new double[count];
        taken = new double[count][][];
        for (int p = 0; p < count; p++) {
            taken[p] = Arrays.stream(processes.get(p).options()).map(each -> new double[each.length]).toArray(double[][]::new);
        }
        for (int p = 0; p < count; p++) chosen[p] = Arrays.stream(taken[p]).map(each -> new long[each.length]).toArray(long[][]::new);
        makers = makers();
        for (int id = 0; id < base.length; id++) base[id] = stock[id] > 0 ? 1 : Double.POSITIVE_INFINITY;
    }

    /** Leaves out what would close a loop, seen from the order. */
    private int[][] makers() {
        int order = processes.size() - 1;
        var all = new ArrayList<List<Integer>>();
        var kept = new ArrayList<List<Integer>>();
        for (int i = 0; i < stock.length; i++) {
            all.add(new ArrayList<>());
            kept.add(new ArrayList<>());
        }
        for (int p = 0; p < order; p++) all.get(processes.get(p).output()).add(p);
        boolean[] seen = new boolean[stock.length], onPath = new boolean[stock.length];
        // Entries are a material, which of its recipes, and which of that one's inputs.
        var path = new ArrayDeque<int[]>();
        for (int start : inputs(order)) {
            if (seen[start]) continue;
            seen[start] = onPath[start] = true;
            path.push(new int[]{start, 0, 0});
            while (!path.isEmpty()) {
                int[] top = path.peek();
                var recipes = all.get(top[0]);
                if (top[1] == recipes.size()) {
                    onPath[top[0]] = false;
                    sorted.add(top[0]);
                    path.pop();
                    continue;
                }
                int recipe = recipes.get(top[1]);
                int[] inputs = inputs(recipe);
                boolean loop = top[2] == 0 && Arrays.stream(inputs).anyMatch(input -> onPath[input]);
                if (loop || top[2] == inputs.length) {
                    if (!loop) kept.get(top[0]).add(recipe);
                    top[1]++;
                    top[2] = 0;
                    continue;
                }
                int input = inputs[top[2]++];
                if (seen[input]) continue;
                seen[input] = onPath[input] = true;
                path.push(new int[]{input, 0, 0});
            }
        }
        Collections.reverse(sorted);
        return kept.stream().map(each -> each.stream().mapToInt(Integer::intValue).toArray()).toArray(int[][]::new);
    }

    private int[] inputs(int process) {
        return Arrays.stream(processes.get(process).options()).flatMapToInt(Arrays::stream).distinct().toArray();
    }

    /**
     * Whole numbers, decided from the order downwards. Rounding makes a large difference further down, so what is left
     * is traded again every now and then, with what the rounding really takes. False if that leads nowhere.
     */
    boolean plan() {
        int order = processes.size() - 1;
        if (!settle()) return false;
        whole[order] = (long) times;
        takeWhole(order);
        int stage = Math.max(1, sorted.size() / STAGES);
        while (next < sorted.size()) {
            if (next > 0 && !settle()) return false;
            for (int end = Math.min(sorted.size(), next + stage); next < end; next++) if (!decide(sorted.get(next))) return false;
        }
        return true;
    }

    private boolean decide(int id) {
        double need = Math.ceil(decided[id] - stock[id]);
        if (makers[id].length == 0 || need <= 0) return true;
        if (need > MAX_AMOUNT) return false;
        long left = (long) need;
        for (int p : makers[id]) left -= (whole[p] = (long) (part[p] * need / processes.get(p).yield())) * processes.get(p).yield();
        // The rest without leaving anything over if possible.
        while (left > 0) {
            int best = -1;
            for (int p : makers[id]) if (part[p] > 0) {
                long yield = processes.get(p).yield(), known = best < 0 ? 0 : processes.get(best).yield();
                if (best < 0 || (yield <= left ? known > left || yield > known : known > left && yield < known)) best = p;
            }
            if (best < 0) return false;
            long more = Math.max(1, left / processes.get(best).yield());
            whole[best] += more;
            left -= more * processes.get(best).yield();
        }
        for (int p : makers[id]) takeWhole(p);
        return true;
    }

    private void takeWhole(int process) {
        var recipe = processes.get(process);
        for (int i = 0; i < recipe.options().length; i++) {
            double[] share = taken[process][i];
            long need = whole[process] * recipe.amounts()[i], left = need;
            int most = 0;
            for (int k = 0; k < share.length; k++) {
                left -= chosen[process][i][k] = (long) (share[k] * need);
                if (share[k] > share[most]) most = k;
            }
            chosen[process][i][most] += left;
            for (int k = 0; k < share.length; k++) decided[recipe.options()[i][k]] += chosen[process][i][k];
        }
    }

    long runs(int process) { return whole[process]; }

    /** How much of an input to take from one of its options. */
    long amount(int process, int input, int option) { return chosen[process][input][option]; }

    /** False if that leads nowhere. */
    private boolean settle() {
        double pace = 1 / keenness, last = Double.POSITIVE_INFINITY, best = last;
        int since = 0;
        while (true) {
            if (!trade()) return false;
            double error = 0;
            for (int id : sorted) if (makers[id].length == 0 && demand[id] > 0) error = Math.max(error, demand[id] / stock[id] - 1);
            if (error < CLOSE || work > MAX_WORK) return true;
            if (error < 0.9 * best) {
                best = error;
                since = 0;
            } else if (++since > PATIENCE) {
                // Close enough, unless being choosier helps.
                if (keenness >= MAX_KEENNESS) return true;
                keenness *= 2;
                pace = 1 / keenness;
                best = last = Double.POSITIVE_INFINITY;
                since = 0;
            }
            pace = error > last ? pace / 2 : pace * 1.1;
            last = error;
            for (int id : sorted) if (makers[id].length == 0 && stock[id] > 0) {
                base[id] *= Math.exp(pace * Math.max(-2, Math.min(2, Math.log(Math.max(demand[id], 1e-9) / stock[id]))));
            }
        }
    }

    private boolean trade() {
        for (int i = sorted.size() - 1; i >= next; i--) {
            int id = sorted.get(i);
            price[id] = makers[id].length == 0 ? base[id] : 0;
            if (makers[id].length == 0) continue;
            double least = Double.POSITIVE_INFINITY;
            for (int p : makers[id]) least = Math.min(least, part[p] = cost(p) / processes.get(p).yield());
            if (least == Double.POSITIVE_INFINITY) {
                // Only what is there.
                price[id] = base[id];
                makers[id] = new int[0];
                continue;
            }
            double total = 0;
            for (int p : makers[id]) {
                double cost = part[p];
                part[p] = Math.pow(least / cost, keenness);
                total += part[p];
                if (part[p] > 0) price[id] += part[p] * cost;
            }
            price[id] /= total;
            for (int p : makers[id]) part[p] /= total;
        }
        int order = processes.size() - 1;
        System.arraycopy(decided, 0, demand, 0, demand.length);
        if (whole[order] == 0) {
            if (!(cost(order) < Double.POSITIVE_INFINITY)) return false;
            take(order, times);
        }
        for (int id : sorted.subList(next, sorted.size())) {
            double left = Math.max(0, demand[id] - stock[id]);
            for (int p : makers[id]) take(p, part[p] * left / processes.get(p).yield());
        }
        return true;
    }

    /** Also leaves in {@code taken} which part of each input comes from which option. */
    private double cost(int process) {
        var recipe = processes.get(process);
        double cost = 0;
        for (int i = 0; i < recipe.options().length; i++) {
            int[] options = recipe.options()[i];
            double[] share = taken[process][i];
            work += options.length;
            double least = Double.POSITIVE_INFINITY;
            for (int option : options) least = Math.min(least, price[option]);
            if (least == Double.POSITIVE_INFINITY) return least;
            double total = 0, mean = 0;
            for (int k = 0; k < options.length; k++) {
                share[k] = options.length == 1 ? 1 : Math.pow(least / price[options[k]], keenness);
                total += share[k];
                if (share[k] > 0) mean += share[k] * price[options[k]];
            }
            for (int k = 0; k < options.length; k++) share[k] /= total;
            cost += mean / total * recipe.amounts()[i];
        }
        return cost;
    }

    private void take(int process, double executions) {
        var recipe = processes.get(process);
        for (int i = 0; i < recipe.options().length; i++) for (int k = 0; k < recipe.options()[i].length; k++) {
            demand[recipe.options()[i][k]] += executions * recipe.amounts()[i] * taken[process][i][k];
        }
    }
}
