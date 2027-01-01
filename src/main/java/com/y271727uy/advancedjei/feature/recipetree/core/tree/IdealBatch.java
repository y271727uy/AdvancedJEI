package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeAmounts;
import com.y271727uy.computatio.api.amount.PlannerAmount;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** A client-thread snapshot. The worker has no access to item stacks or JEI. */
public record IdealBatch(List<Step> steps) {
    public IdealBatch {
        steps = List.copyOf(steps);
    }

    public record Step(String key, int parent, int input, long output) {}

    public PlannerAmount solve(BooleanSupplier cancelled) {
        Map<String, Fraction> craftShares = new LinkedHashMap<>();
        Fraction[] counts = new Fraction[steps.size()];
        for (int i = 0; i < steps.size(); i++) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            Step step = steps.get(i);
            Fraction need = step.parent < 0 ? Fraction.of(step.input, 1) : counts[step.parent].multiply(step.input);
            counts[i] = need.divide(step.output);
            craftShares.merge(step.key, counts[i], Fraction::add);
        }
        PlannerAmount total = PlannerAmount.ONE;
        for (Fraction share : craftShares.values()) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            PlannerAmount denominator = share.den;
            if (denominator.compareTo(PlannerAmount.ONE) <= 0) continue;
            PlannerAmount factor = denominator.divide(total.gcd(denominator));
            PlannerAmount next = total.multiply(factor);
            if (next.compareTo(TreeAmounts.MAX) >= 0) {
                return TreeAmounts.MAX;
            }
            total = next;
        }
        return TreeAmounts.order(total);
    }

    private record Fraction(PlannerAmount num, PlannerAmount den) {
        static Fraction of(long num, long den) {
            return reduce(PlannerAmount.of(num), PlannerAmount.of(den));
        }

        static Fraction reduce(PlannerAmount num, PlannerAmount den) {
            if (num.signum() <= 0) {
                return new Fraction(PlannerAmount.ZERO, PlannerAmount.ONE);
            }
            PlannerAmount g = num.gcd(den);
            return g.compareTo(PlannerAmount.ONE) > 0
                ? new Fraction(num.divide(g), den.divide(g))
                : new Fraction(num, den);
        }

        Fraction multiply(long factor) {
            if (factor <= 0 || num.signum() <= 0) {
                return new Fraction(PlannerAmount.ZERO, PlannerAmount.ONE);
            }
            PlannerAmount f = PlannerAmount.of(factor);
            PlannerAmount g = f.gcd(den);
            return new Fraction(num.multiply(f.divide(g)), den.divide(g));
        }

        Fraction divide(long divisor) {
            if (divisor <= 1 || num.signum() <= 0) {
                return this;
            }
            PlannerAmount d = PlannerAmount.of(divisor);
            PlannerAmount g = num.gcd(d);
            return new Fraction(num.divide(g), den.multiply(d.divide(g)));
        }

        Fraction add(Fraction other) {
            if (other.num.signum() <= 0) return this;
            if (num.signum() <= 0) return other;
            PlannerAmount g = den.gcd(other.den);
            PlannerAmount leftScale = other.den.divide(g);
            PlannerAmount rightScale = den.divide(g);
            PlannerAmount nextNum = num.multiply(leftScale).add(other.num.multiply(rightScale));
            PlannerAmount nextDen = den.multiply(leftScale);
            return reduce(nextNum, nextDen);
        }
    }
}
