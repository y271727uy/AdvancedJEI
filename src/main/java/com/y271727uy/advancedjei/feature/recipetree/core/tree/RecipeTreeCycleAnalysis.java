package com.y271727uy.advancedjei.feature.recipetree.core.tree;

import com.y271727uy.computatio.api.amount.PlannerAmount;
import com.y271727uy.advancedjei.feature.recipetree.core.model.CycleMaterial;
import com.y271727uy.advancedjei.feature.recipetree.core.util.TreeStacks;
import com.y271727uy.computatio.api.cycle.CycleLimits;
import com.y271727uy.computatio.api.cycle.CyclePlan;
import com.y271727uy.computatio.api.cycle.CycleProblem;
import com.y271727uy.computatio.api.cycle.CycleStatus;
import com.y271727uy.computatio.api.cycle.FailureMemo;
import com.y271727uy.computatio.api.graph.Graphs;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

public final class RecipeTreeCycleAnalysis {
    private static final CycleLimits LIMITS = new CycleLimits(128, 256, 4096, 2048, 64, 8L << 20);
    private static final int MAX_COMPONENTS = 12;
    private static final int MAX_CACHED_REPORTS = 64;
    private final List<Route> routes = new ArrayList<>();
    private final Set<String> relevant = new LinkedHashSet<>();
    private final Map<RecipeTreeNode, Integer> membership = new LinkedHashMap<>();
    private final Object memoLock = new Object();
    private final FailureMemo<Integer, String, Long, CycleStatus> failureMemo = new FailureMemo<>(0L);
    private final Map<ReportCacheKey, Report> reportCache = new LinkedHashMap<>(MAX_CACHED_REPORTS, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ReportCacheKey, Report> eldest) {
            return size() > MAX_CACHED_REPORTS;
        }
    };

    private record ReportCacheKey(int routeIndex, BigInteger goalAmount, boolean needsFirstTemplate, Map<String, Long> stock) {}

    public record Report(
        Set<String> members,
        String goalKey,
        BigInteger goalAmount,
        CycleStatus status,
        Map<String, BigInteger> requiredSeed,
        Map<String, BigInteger> seedShortfall,
        Map<String, BigInteger> externalDemand,
        Map<String, BigInteger> firings,
        List<CyclePlan.Run<String>> runs,
        Map<String, String> recipeLabels,
        String detail
    ) {
        public Report {
            members = Collections.unmodifiableSet(new LinkedHashSet<>(members));
            requiredSeed = Collections.unmodifiableMap(new LinkedHashMap<>(requiredSeed));
            seedShortfall = Collections.unmodifiableMap(new LinkedHashMap<>(seedShortfall));
            externalDemand = Collections.unmodifiableMap(new LinkedHashMap<>(externalDemand));
            firings = Collections.unmodifiableMap(new LinkedHashMap<>(firings));
            runs = List.copyOf(runs);
            recipeLabels = Collections.unmodifiableMap(new LinkedHashMap<>(recipeLabels));
            detail = detail == null ? "" : detail;
        }
    }

    private record Route(RecipeTreeNode entry, List<RecipeTreeNode> producers, Set<String> members) {}

    private record Component(
        int routeIndex,
        Set<String> members,
        String goalKey,
        BigInteger goalAmount,
        Map<String, Long> componentStock,
        CycleProblem<String, String> problem,
        Map<String, String> recipeLabels,
        String unsupportedReason,
        boolean needsFirstTemplate
    ) {
    }

    public static final class Prepared {
        private final RecipeTreeCycleAnalysis owner;
        private final List<Component> components;

        private Prepared(RecipeTreeCycleAnalysis owner, List<Component> components) {
            this.owner = owner;
            this.components = List.copyOf(components);
        }

        Job solveAsync(Executor executor) {
            List<CompletableFuture<CyclePlan<String, String>>> tasks = new ArrayList<>();
            List<CompletableFuture<Report>> reports = new ArrayList<>();
            for (Component component : components) {
                if (component.problem() == null) {
                    reports.add(CompletableFuture.completedFuture(unsupportedReport(component)));
                    continue;
                }
                ReportCacheKey cacheKey = new ReportCacheKey(
                    component.routeIndex(),
                    component.goalAmount(),
                    component.needsFirstTemplate(),
                    component.componentStock()
                );
                FailureMemo.Request<Integer, String, Long> memoRequest = new FailureMemo.Request<>(
                    component.routeIndex(),
                    Map.of(component.goalKey(), PlannerAmount.of(component.goalAmount()).longValueSaturated()),
                    component.componentStock(),
                    Map.of()
                );
                Report shortcut = owner.lookupMemo(cacheKey, memoRequest, component);
                if (shortcut != null) {
                    reports.add(CompletableFuture.completedFuture(shortcut));
                    continue;
                }
                var task = component.problem().solveAsync(LIMITS, executor);
                tasks.add(task);
                reports.add(task.handle((plan, failure) -> {
                    if (failure != null) {
                        CycleStatus status = task.isCancelled() ? CycleStatus.CANCELLED : CycleStatus.UNKNOWN_BUDGET;
                        Report failed = new Report(component.members(), component.goalKey(), component.goalAmount(),
                            status, Map.of(), Map.of(), Map.of(), Map.of(), List.of(), component.recipeLabels(), "");
                        owner.recordMemo(cacheKey, memoRequest, failed);
                        return failed;
                    }
                    var seed = new LinkedHashMap<>(plan.requiredSeed());
                    var missing = new LinkedHashMap<>(plan.seedShortfall());
                    CycleStatus status = plan.status();
                    if (component.needsFirstTemplate()) {
                        seed.put(component.goalKey(), BigInteger.ONE);
                        missing.put(component.goalKey(), BigInteger.ONE);
                        if (status.solved()) status = CycleStatus.INSUFFICIENT_EXTERNAL_INPUT;
                    }
                    Report built = new Report(component.members(), component.goalKey(), component.goalAmount(), status,
                        seed, missing, plan.externalDemand(), plan.firings(),
                        plan.runs(), component.recipeLabels(), "");
                    owner.recordMemo(cacheKey, memoRequest, built);
                    return built;
                }));
            }
            return new Job(tasks, CompletableFuture.allOf(reports.toArray(CompletableFuture[]::new))
                .thenApply(done -> reports.stream().map(CompletableFuture::join).toList()));
        }
    }

    public static final class Job {
        private final List<CompletableFuture<CyclePlan<String, String>>> tasks;
        private final CompletableFuture<List<Report>> completion;

        private Job(List<CompletableFuture<CyclePlan<String, String>>> tasks,
                    CompletableFuture<List<Report>> completion) {
            this.tasks = List.copyOf(tasks);
            this.completion = completion;
        }

        public CompletableFuture<List<Report>> completion() {
            return completion;
        }

        public void cancel() {
            tasks.forEach(task -> task.cancel(false));
        }
    }

    RecipeTreeCycleAnalysis(List<RecipeTreeNode> nodes) {
        boolean hasFeedback = false;
        for (RecipeTreeNode node : nodes) {
            if (node.feedback() != null) {
                hasFeedback = true;
                break;
            }
        }
        if (!hasFeedback) return;
        var groups = Graphs.stronglyConnectedComponents(nodes, node ->
            node.feedback() == null ? node.children() : List.of(node.feedback()));
        for (List<RecipeTreeNode> group : groups) {
            if (group.size() < 2) continue;
            RecipeTreeNode entry = group.get(group.size() - 1);
            Set<String> members = new LinkedHashSet<>();
            List<RecipeTreeNode> producers = new ArrayList<>();
            for (RecipeTreeNode node : group) {
                node.markCycle();
                membership.put(node, routes.size());
                members.add(node.ingredientKey());
                if (node.recipe() == null) continue;
                producers.add(node);
                for (RecipeTreeNode child : node.children()) relevant.add(child.ingredientKey());
                for (var slot : node.recipe().cycleOutputs()) {
                    for (var output : slot) relevant.add(output.key());
                }
            }
            relevant.addAll(members);
            routes.add(new Route(entry, producers, members));
        }
    }

    // Route indices remain stable for memoized solutions. Only the displayed
    // reports are packed, so hidden components use no solver slots.
    private final BitSet active = new BitSet();

    boolean selectVisible(List<RecipeTreeNode> visible) {
        if (routes.isEmpty()) return false;
        BitSet next = new BitSet();
        for (var node : visible) {
            if (!node.expanded() || node.recipe() == null) continue;
            Integer index = membership.get(node);
            if (index != null) next.set(index);
        }
        if (active.equals(next)) return false;
        active.clear();
        active.or(next);
        return true;
    }

    boolean isEmpty() { return active.isEmpty(); }

    Report report(RecipeTreeNode node, List<Report> reports) {
        int index = membership.getOrDefault(node, -1);
        if (index < 0 || !active.get(index)) return null;
        int position = active.get(0, index).cardinality();
        return position < reports.size() ? reports.get(position) : null;
    }

    boolean stockMatches(Map<String, Long> inventory, Map<String, Long> previous) {
        if (previous == null || previous.size() != relevant.size()) return false;
        for (String key : relevant) {
            long current = inventory.getOrDefault(key, 0L);
            Long prev = previous.get(key);
            if (prev == null || prev.longValue() != current) return false;
        }
        return true;
    }

    Map<String, Long> relevantStock(Map<String, Long> inventory) {
        Map<String, Long> stock = new LinkedHashMap<>(relevant.size() * 2);
        for (String key : relevant) stock.put(key, inventory.getOrDefault(key, 0L));
        return stock;
    }

    Prepared prepare(Map<String, Long> stock) {
        List<Component> problems = new ArrayList<>(routes.size());
        for (int routeIndex = active.nextSetBit(0); routeIndex >= 0; routeIndex = active.nextSetBit(routeIndex + 1)) {
            Route route = routes.get(routeIndex);
            if (problems.size() >= MAX_COMPONENTS) {
                RecipeTreeNode entry = route.entry();
                problems.add(new Component(routeIndex, route.members(), entry.ingredientKey(),
                    TreeStacks.mapAmount(entry.stack(), entry.amount()).toBigInteger(), Map.of(), null, Map.of(), null, false));
                continue;
            }
            problems.add(buildComponent(routeIndex, route, stock));
        }
        return new Prepared(this, problems);
    }

    private Report lookupMemo(
        ReportCacheKey cacheKey,
        FailureMemo.Request<Integer, String, Long> memoRequest,
        Component component
    ) {
        synchronized (memoLock) {
            Report exact = reportCache.get(cacheKey);
            if (exact != null) return exact;
            if (component.needsFirstTemplate()) return null;
            try {
                CycleStatus dominated = failureMemo.dominating(memoRequest, () -> {});
                if (dominated != null) {
                    return new Report(component.members(), component.goalKey(), component.goalAmount(),
                        dominated, Map.of(), Map.of(), Map.of(), Map.of(), List.of(), component.recipeLabels(), "");
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return null;
        }
    }

    private void recordMemo(
        ReportCacheKey cacheKey,
        FailureMemo.Request<Integer, String, Long> memoRequest,
        Report report
    ) {
        CycleStatus status = report.status();
        if (status == CycleStatus.CANCELLED) return;
        synchronized (memoLock) {
            reportCache.put(cacheKey, report);
            if (!cacheKey.needsFirstTemplate() && isMonotoneFailure(status)) {
                failureMemo.recordFailure(memoRequest, status);
            }
        }
    }

    private static boolean isMonotoneFailure(CycleStatus status) {
        return status == CycleStatus.UNKNOWN_BUDGET
            || status == CycleStatus.TOO_COMPLEX
            || status == CycleStatus.UNREPRESENTABLE;
    }

    private static Component buildComponent(int routeIndex, Route route, Map<String, Long> stock) {
        RecipeTreeNode entry = route.entry();
        String goal = entry.ingredientKey();
        BigInteger amount = TreeStacks.mapAmount(entry.stack(), entry.amount()).toBigInteger();
        var builder = CycleProblem.<String, String>builder();
        route.members().forEach(builder::member);
        Map<String, String> labels = new LinkedHashMap<>();
        Set<String> keys = new LinkedHashSet<>(route.members());
        int id = 0;
        for (RecipeTreeNode node : route.producers()) {
            var snapshot = node.recipe();
            var ref = snapshot.ref();
            String variant = ref.key() + "#" + id;
            labels.put(variant, node.ingredientKey());
            String reason = snapshot.cycleUnsupportedReason();
            if (!reason.isEmpty()) {
                return new Component(routeIndex, route.members(), goal, amount, Map.of(), null, labels, reason, false);
            }
            if (snapshot.cycleOutputs().isEmpty() || snapshot.unsupportedInputs()) {
                return new Component(routeIndex, route.members(), goal, amount, Map.of(), null, labels, "Incomplete recipe", false);
            }
            var spec = builder.recipe(variant, id++);
            // A merged input choice applies to every original slot in its group.
            Map<Integer, String> selected = new LinkedHashMap<>();
            for (RecipeTreeNode child : node.children()) {
                for (int slot : child.inputSlotIndexes()) selected.put(slot, child.ingredientKey());
            }
            if (selected.isEmpty()) {
                return new Component(routeIndex, route.members(), goal, amount, Map.of(), null, labels, "Incomplete recipe", false);
            }
            for (int i = 0; i < snapshot.cycleInputs().size(); i++) {
                var slot = snapshot.cycleInputs().get(i);
                if (slot.isEmpty()) continue; // Empty spaces in a shaped recipe.
                String key = selected.get(i);
                CycleMaterial matched = null;
                int matches = 0;
                for (CycleMaterial material : slot) {
                    if (material.key().equals(key)) {
                        matched = material;
                        if (++matches > 1) break;
                    }
                }
                if (matches != 1) {
                    return new Component(routeIndex, route.members(), goal, amount, Map.of(), null, labels, "Unresolved input slot", false);
                }
                spec.input(key, matched.amount());
                keys.add(key);
                if (!route.members().contains(key)) builder.boundary(key).importCap(key, 0L);
            }
            for (var slot : snapshot.cycleOutputs()) {
                if (slot.size() != 1) {
                    return new Component(routeIndex, route.members(), goal, amount, Map.of(), null, labels, "Ambiguous output", false);
                }
                var output = slot.get(0);
                keys.add(output.key());
                spec.output(output.key(), output.amount());
            }
            spec.add();
        }
        Map<String, Long> componentStock = new LinkedHashMap<>(keys.size() * 2);
        for (String key : keys) {
            long available = Math.max(0L, stock.getOrDefault(key, 0L));
            componentStock.put(key, available);
            builder.stock(key, available);
        }
        boolean needsFirstTemplate = entry.duplicatesTemplate() && id == 1 && amount.signum() > 0
            && stock.getOrDefault(goal, 0L) == 0L;
        if (needsFirstTemplate) {
            componentStock.put(goal, 1L);
            builder.stock(goal, 1L);
        }
        builder.required(goal, amount);
        builder.growthSelfLoop(route.members().size() == 1 && id == 1);
        return new Component(routeIndex, route.members(), goal, amount, Map.copyOf(componentStock),
            builder.build(), labels, "", needsFirstTemplate);
    }

    private static Report unsupportedReport(Component component) {
        return new Report(component.members(), component.goalKey(), component.goalAmount(),
            component.unsupportedReason() == null ? CycleStatus.TOO_COMPLEX : CycleStatus.UNSUPPORTED_PATTERN,
            Map.of(), Map.of(), Map.of(), Map.of(), List.of(), component.recipeLabels(), component.unsupportedReason());
    }
}
