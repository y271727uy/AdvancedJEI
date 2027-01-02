package com.y271727uy.advancedjei.feature.recipetree.core.plan;

import com.y271727uy.advancedjei.feature.recipetree.core.plan.ShortageProof.Process;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

public final class ShortageProofCheck {
    private static boolean missing(List<Process> processes, Process order, long times, long... stock) {
        return new ShortageProof(processes, order, BigInteger.valueOf(times),
            Arrays.stream(stock).mapToObj(BigInteger::valueOf).toArray(BigInteger[]::new)).find(ShortageProof.MAX_ROUNDS);
    }

    private static Process process(int output, long yield, int input, long amount) {
        return new Process(output, yield, new int[][]{{input}}, new long[]{amount});
    }

    public static void main(String[] args) {
        // Blocks (1) and ingots (2) without ore. Nine ingots per block, whatever is packed or unpacked.
        var metal = List.of(process(1, 1, 2, 9), process(2, 9, 1, 1));
        if (!missing(metal, process(0, 1, 2, 3), 7, 0, 2, 2)) throw new AssertionError("20 ingots are not enough for 21");
        if (missing(metal, process(0, 1, 2, 3), 7, 0, 2, 3)) throw new AssertionError("21 ingots are enough");

        // Whatever is run one recipe after another from some stock can be made from it, also with loops that gain something.
        var random = new Random(11);
        int proven = 0, orders = 0;
        for (int round = 0; round < 200_000; round++) {
            int materials = 4 + random.nextInt(6);
            var processes = new ArrayList<Process>();
            for (int p = 2 + random.nextInt(9); p > 0; p--) processes.add(random(random, materials, 1 + random.nextInt(materials - 1)));
            var order = random(random, materials, 0);
            long[] stock = new long[materials], start = new long[materials];
            for (int id = 1; id < materials; id++) if (random.nextBoolean()) stock[id] = start[id] = random.nextInt(12);
            for (int turn = 0; turn < 12; turn++) {
                var process = processes.get(random.nextInt(processes.size()));
                if (run(process, stock, random)) stock[process.output()] += process.yield();
            }
            long times = 0;
            while (times < 20 && run(order, stock, random)) times++;
            if (times == 0) continue;
            orders++;
            if (missing(processes, order, times, start)) throw new AssertionError("round " + round + " is possible: " + processes + order + times + Arrays.toString(start));
            if (missing(processes, order, times * 50, start)) proven++;
        }
        if (orders < 20_000 || proven < orders / 4) throw new AssertionError("too few: " + proven + " of " + orders);
        System.out.println("shortage proof OK, " + proven + " of " + orders);
    }

    private static Process random(Random random, int materials, int output) {
        int[][] options = new int[1 + random.nextInt(3)][];
        long[] amounts = new long[options.length];
        for (int i = 0; i < options.length; i++) {
            options[i] = random.ints(1 + random.nextInt(2), 1, materials).distinct().toArray();
            amounts[i] = 1 + random.nextInt(4);
        }
        return new Process(output, 1 + random.nextInt(4), options, amounts);
    }

    private static boolean run(Process process, long[] stock, Random random) {
        long[] left = stock.clone();
        for (int i = 0; i < process.amounts().length; i++) for (long n = process.amounts()[i]; n > 0; n--) {
            int[] options = process.options()[i];
            int first = random.nextInt(options.length), taken = -1;
            for (int k = 0; k < options.length && taken < 0; k++) if (left[options[(first + k) % options.length]] > 0) taken = options[(first + k) % options.length];
            if (taken < 0) return false;
            left[taken]--;
        }
        System.arraycopy(left, 0, stock, 0, stock.length);
        return true;
    }
}
