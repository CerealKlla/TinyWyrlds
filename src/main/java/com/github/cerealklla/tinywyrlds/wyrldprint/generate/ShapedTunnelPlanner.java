package com.github.cerealklla.tinywyrlds.wyrldprint.generate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;

import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintCell;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintPoint;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintRecord;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintSpawn;
import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintType;
import com.github.cerealklla.tinywyrlds.wyrldprint.connector.ConnectorPointSize;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Rotation;

/**
 * Shape-preserving multi-door Tunnel layout planner -- rewritten 2026-11-30 after live reports that
 * underground exits still landed "nowhere near" where the real-world doors sit relative to each
 * other. Explicit user acceptance target: after fitting rotation + uniform scale (compass and size
 * don't matter, mirroring does), every exit must sit within 5% of the layout's span of where it
 * belongs, in at least 95% of generations, and the tunnel's area must never exceed 2x the doors'
 * own real-world area (scale capped at {@link #MAX_SCALE}, i.e. area ratio {@code < 2}).
 *
 * <p><b>Why the previous design could never hit that</b>: it only ever chained straight
 * pass-through pieces between forks, so once a branch left a fork it could only travel in that one
 * direction -- an exit could only land on target if the target happened to lie on a straight line
 * out of a fork exit. The sewer content set has no dedicated bend pieces at all, only straight
 * pieces and 3/4-way junctions.
 *
 * <p><b>This design</b>:
 * <ol>
 * <li>Target positions: each real door's horizontal offset from the group centroid, uniformly
 *     scaled (span normalized toward {@link #TARGET_SPAN_CELLS}, capped at {@link #MAX_SCALE}) and
 *     rotated by a per-attempt random angle (compass is irrelevant).</li>
 * <li>Topology: a nearest-neighbor merge tree over the targets, re-rooted at one door, with every
 *     internal (junction) node positioned at the coordinate-wise median of its neighbours -- the
 *     rectilinear Steiner point for a degree-3 node -- then pushed away from adjacent doors so a
 *     junction never sits where an entrance has to go, and merged with a very close neighbouring
 *     junction when one 4-way piece can serve both.</li>
 * <li>Routing: every tree edge is grown with a weighted A* search over real piece placements.
 *     Any multi-exit piece may be used mid-corridor as a turn (its unused exits are sealed later,
 *     same as every other leftover frontier), which is what lets a corridor actually reach an
 *     arbitrary point with catalogs that have no bend pieces. A door edge only succeeds once an
 *     ENTRANCE can be placed with its spawn point within {@code leafTolerance} of the target.</li>
 * </ol>
 * Everything works off whatever pieces the caller passes in (no assumptions about the sewer set
 * specifically), and is deterministic given its {@link Random} -- so the offline test can drive the
 * exact production code with the real saved WyrldPrints.
 */
final class ShapedTunnelPlanner {

    private ShapedTunnelPlanner() {
    }

    /** Linear scale cap: area scales with its square, 1.35^2 = 1.82, safely under the explicit
     *  "never exceed 2x the area" rule even after the per-door positional slack. */
    static final double MAX_SCALE = 1.35;
    /** Large layouts are shrunk toward this span (in cells) to keep piece counts sane. */
    static final double TARGET_SPAN_CELLS = 150.0;
    static final double MIN_PAIR_CELLS = 16.0;
    /** Stop retrying once the worst door pair is within this fraction of the span (target: 5%). */
    static final double GOOD_ENOUGH_PAIR_FRACTION = 0.03;
    static final int ATTEMPTS = 24;
    static final int MAX_EXPANSIONS_PER_EDGE = 6000;
    static final int SATISFICE_AFTER = 1200;
    /** Wall-clock cap for one whole plan (it runs on the server thread when a door is first used):
     *  once passed, every search returns its best so far and no further attempts start. */
    static final long TIME_BUDGET_NANOS = 2_500_000_000L;
    /** No new attempt starts after this much time -- small layouts plan in milliseconds and get
     *  many tries, large ones stop after the first few. */
    static final long ATTEMPT_BUDGET_NANOS = 800_000_000L;
    static final double HEURISTIC_WEIGHT = 2.5;
    static final double PIECE_PENALTY = 1.0;
    /** Cost per exit a corridor piece leaves unused (each becomes a sealed stub) -- keeps corridors
     *  built from straight pieces, with junction pieces only where a turn is actually needed. */
    static final double STUB_PENALTY = 12.0;
    static final double FORK_TOLERANCE = 4.0;
    static final double MIN_FORK_LEAF_DISTANCE = 11.0;
    static final double CONTRACT_DISTANCE = 7.0;
    /** Extra cost for starting an edge from some other leftover stub instead of its assigned exit. */
    static final double LEFTOVER_SEED_COST = 8.0;
    static final double RESERVE_RADIUS = 5.0;
    static final double RESERVE_PENALTY = 60.0;

    // ------------------------------------------------------------------------------------------
    // Geometry
    // ------------------------------------------------------------------------------------------

    /** One saved piece at one rotation, with every offset already rotated. */
    static final class Shape {
        final WyrldPrintRecord record;
        final Rotation rotation;
        final int[] cf;
        final int[] cl;
        final int[] cy;
        final boolean[] solid;
        final Map<Long, Boolean> cells;
        final List<Pt> points = new ArrayList<>();
        final int minF, maxF, minL, maxL, minY, maxY;
        /** Rotated spawn offset (forward, lateral), or the piece's centre if it has none. */
        final double spawnF, spawnL;

        Shape(WyrldPrintRecord record, Rotation rotation) {
            this.record = record;
            this.rotation = rotation;
            int n = record.cells().size();
            cf = new int[n];
            cl = new int[n];
            cy = new int[n];
            solid = new boolean[n];
            cells = new HashMap<>(n * 2);
            int a = Integer.MAX_VALUE, b = Integer.MIN_VALUE, c = Integer.MAX_VALUE, d = Integer.MIN_VALUE;
            int e = Integer.MAX_VALUE, g = Integer.MIN_VALUE;
            for (int i = 0; i < n; i++) {
                WyrldPrintCell cell = record.cells().get(i);
                int[] r = OneOffGenerator.rotateForwardLateral(cell.relForward(), cell.relLateral(), rotation);
                cf[i] = r[0];
                cl[i] = r[1];
                cy[i] = cell.relY();
                solid[i] = !cell.state().isAir();
                cells.put(key(r[0], r[1], cell.relY()), solid[i]);
                a = Math.min(a, r[0]);
                b = Math.max(b, r[0]);
                c = Math.min(c, r[1]);
                d = Math.max(d, r[1]);
                e = Math.min(e, cell.relY());
                g = Math.max(g, cell.relY());
            }
            for (WyrldPrintPoint point : record.points()) {
                int[] r = OneOffGenerator.rotateForwardLateral(point.relForward(), point.relLateral(), rotation);
                Direction facing = point.facing().map(rotation::rotate).orElse(null);
                points.add(new Pt(point, r[0], r[1], point.relY(), point.wall(), facing, point.size()));
                a = Math.min(a, r[0]);
                b = Math.max(b, r[0]);
                c = Math.min(c, r[1]);
                d = Math.max(d, r[1]);
            }
            if (n == 0) {
                e = 0;
                g = 0;
            }
            minF = a;
            maxF = b;
            minL = c;
            maxL = d;
            minY = e;
            maxY = g;
            if (!record.spawnPoints().isEmpty()) {
                WyrldPrintSpawn spawn = record.spawnPoints().get(0);
                int[] r = OneOffGenerator.rotateForwardLateral(spawn.relForward(), spawn.relLateral(), rotation);
                spawnF = r[0];
                spawnL = r[1];
            } else {
                spawnF = (a + b) / 2.0;
                spawnL = (c + d) / 2.0;
            }
        }
    }

    /** A connector point of a {@link Shape}, already rotated. {@code facing} is null for a floor point. */
    record Pt(WyrldPrintPoint src, int f, int l, int y, boolean wall, Direction facing, ConnectorPointSize size) {
    }

    /** A shape at a concrete origin. {@code consumed} is the shape's own point used to attach (null for a free placement). */
    static final class Placed {
        final Shape shape;
        final int of, ol, oy;
        final Pt consumed;
        /** {@link Space#conflicts} visit stamp -- dedupes a piece spanning several buckets without allocating a set per query. */
        int visitStamp;

        Placed(Shape shape, int of, int ol, int oy, Pt consumed) {
            this.shape = shape;
            this.of = of;
            this.ol = ol;
            this.oy = oy;
            this.consumed = consumed;
        }

        int minF() { return of + shape.minF; }
        int maxF() { return of + shape.maxF; }
        int minL() { return ol + shape.minL; }
        int maxL() { return ol + shape.maxL; }
        int minY() { return oy + shape.minY; }
        int maxY() { return oy + shape.maxY; }

        boolean boxOverlaps(Placed o) {
            return minF() <= o.maxF() && o.minF() <= maxF() && minL() <= o.maxL() && o.minL() <= maxL()
                    && minY() <= o.maxY() && o.minY() <= maxY();
        }

        double centerF() { return of + (shape.minF + shape.maxF) / 2.0; }
        double centerL() { return ol + (shape.minL + shape.maxL) / 2.0; }
        double spawnF() { return of + shape.spawnF; }
        double spawnL() { return ol + shape.spawnL; }

        /** Same conflict rule as {@code OneOffGenerator#findCollisions}: only a solid-vs-air disagreement on one cell is a clash. */
        boolean conflictsWith(Placed o) {
            if (!boxOverlaps(o)) {
                return false;
            }
            Placed small = shape.cf.length <= o.shape.cf.length ? this : o;
            Placed big = small == this ? o : this;
            Shape s = small.shape;
            for (int i = 0; i < s.cf.length; i++) {
                int wf = small.of + s.cf[i];
                int wl = small.ol + s.cl[i];
                int wy = small.oy + s.cy[i];
                Boolean other = big.shape.cells.get(key(wf - big.of, wl - big.ol, wy - big.oy));
                if (other != null && other != s.solid[i]) {
                    return true;
                }
            }
            return false;
        }

        Open openAt(Pt pt) {
            return new Open(of + pt.f(), ol + pt.l(), oy + pt.y(), pt.wall(), pt.facing(), pt.size(), shape.record.type(), this, pt);
        }
    }

    /** An open connector point in world-local space. */
    record Open(int f, int l, int y, boolean wall, Direction facing, ConnectorPointSize size, WyrldPrintType ownerType, Placed owner, Pt pt) {
    }

    static long key(int f, int l, int y) {
        return ((long) (f & 0x1FFFFF) << 42) | ((long) (l & 0x1FFFFF) << 21) | (long) (y & 0x1FFFFF);
    }

    /** Every placement of {@code shape} onto {@code frontier} -- the exact matching rule of {@code OneOffGenerator#candidatePlacementsAt}. */
    static void attachments(Open frontier, Shape shape, List<Placed> out) {
        for (Pt p : shape.points) {
            if (p.wall() != frontier.wall() || p.size() != frontier.size()) {
                continue;
            }
            int tf = frontier.f();
            int tl = frontier.l();
            if (frontier.wall()) {
                if (p.facing() == null || frontier.facing() == null || p.facing() != frontier.facing().getOpposite()) {
                    continue;
                }
                tf += frontier.facing().getStepX();
                tl += frontier.facing().getStepZ();
            }
            out.add(new Placed(shape, tf - p.f(), tl - p.l(), frontier.y() - p.y(), p));
        }
    }

    /** Placed pieces, bucketed for fast bbox queries. */
    static final class Space {
        private static final int BUCKET = 16;
        final List<Placed> all = new ArrayList<>();
        private final Map<Long, List<Placed>> buckets = new HashMap<>();

        void add(Placed p) {
            all.add(p);
            for (int bf = Math.floorDiv(p.minF(), BUCKET); bf <= Math.floorDiv(p.maxF(), BUCKET); bf++) {
                for (int bl = Math.floorDiv(p.minL(), BUCKET); bl <= Math.floorDiv(p.maxL(), BUCKET); bl++) {
                    buckets.computeIfAbsent(((long) bf << 32) ^ (bl & 0xFFFFFFFFL), k -> new ArrayList<>()).add(p);
                }
            }
        }

        private int stamp;

        boolean conflicts(Placed cand) {
            int visit = ++stamp;
            for (int bf = Math.floorDiv(cand.minF(), BUCKET); bf <= Math.floorDiv(cand.maxF(), BUCKET); bf++) {
                for (int bl = Math.floorDiv(cand.minL(), BUCKET); bl <= Math.floorDiv(cand.maxL(), BUCKET); bl++) {
                    List<Placed> list = buckets.get(((long) bf << 32) ^ (bl & 0xFFFFFFFFL));
                    if (list == null) {
                        continue;
                    }
                    for (Placed p : list) {
                        if (p.visitStamp == visit) {
                            continue;
                        }
                        p.visitStamp = visit;
                        if (cand.conflictsWith(p)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }
    }

    // ------------------------------------------------------------------------------------------
    // Result
    // ------------------------------------------------------------------------------------------

    /** @param placed every piece, in placement order. @param entranceByDoor the ENTRANCE placed for
     *  each real door, indexed like the input. @param leftovers every connector point left open
     *  (unused junction/turn exits) -- the caller closes or seals them. @param doorErrors each
     *  door's spawn distance from its own target, in cells. */
    record Result(List<Placed> placed, Placed[] entranceByDoor, List<Open> leftovers, double[] doorErrors, double span) {
        double maxError() {
            double m = 0;
            for (double e : doorErrors) {
                m = Math.max(m, e);
            }
            return m;
        }
    }

    // ------------------------------------------------------------------------------------------
    // Entry point
    // ------------------------------------------------------------------------------------------

    /**
     * @param pieces every candidate WyrldPrint (already tag-filtered) -- ROOMs/CONNECTORs with 2+
     *     points become corridor pieces, ROOMs with 3+ points junctions, ENTRANCEs the doors.
     * @param doorsXZ each real-world door's horizontal (x, z).
     * @return the best layout found across {@link #ATTEMPTS}, or {@code null} if none succeeded.
     */
    static Result plan(List<WyrldPrintRecord> pieces, List<double[]> doorsXZ, Random random) {
        int n = doorsXZ.size();
        if (n < 2) {
            return null;
        }
        List<Shape> corridor = new ArrayList<>();
        List<Shape> junctions = new ArrayList<>();
        List<Shape> entrances = new ArrayList<>();
        for (WyrldPrintRecord record : pieces) {
            for (Rotation rotation : Rotation.values()) {
                Shape shape = new Shape(record, rotation);
                if (record.type() == WyrldPrintType.ENTRANCE && record.points().size() == 1) {
                    entrances.add(shape);
                } else if ((record.type() == WyrldPrintType.ROOM || record.type() == WyrldPrintType.CONNECTOR) && record.points().size() >= 2) {
                    corridor.add(shape);
                    if (record.type() == WyrldPrintType.ROOM && record.points().size() >= 3) {
                        junctions.add(shape);
                    }
                }
            }
        }
        if (entrances.isEmpty() || corridor.isEmpty() || (n > 2 && junctions.isEmpty())) {
            return null;
        }

        double cx = 0, cz = 0;
        for (double[] d : doorsXZ) {
            cx += d[0];
            cz += d[1];
        }
        cx /= n;
        cz /= n;
        double realSpan = 0;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                realSpan = Math.max(realSpan, Math.hypot(doorsXZ.get(i)[0] - doorsXZ.get(j)[0], doorsXZ.get(i)[1] - doorsXZ.get(j)[1]));
            }
        }
        double minPair = Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                minPair = Math.min(minPair, Math.hypot(doorsXZ.get(i)[0] - doorsXZ.get(j)[0], doorsXZ.get(i)[1] - doorsXZ.get(j)[1]));
            }
        }
        // Shrink a sprawling layout toward TARGET_SPAN_CELLS, but never so far that the two closest
        // doors end up nearer than MIN_PAIR_CELLS (their entrances physically need the room).
        double scale = realSpan <= 0 ? 1.0
                : Math.min(MAX_SCALE, Math.max(TARGET_SPAN_CELLS / realSpan, minPair <= 0 ? 0 : MIN_PAIR_CELLS / minPair));
        double span = realSpan * scale;
        double leafTolerance = Math.max(1.0, 0.012 * span);

        Result best = null;
        double bestScore = Double.MAX_VALUE;
        long started = System.nanoTime();
        long deadline = started + TIME_BUDGET_NANOS;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            if (attempt > 0 && System.nanoTime() - started > ATTEMPT_BUDGET_NANOS) {
                break;
            }
            double theta = random.nextDouble() * Math.PI * 2;
            double cos = Math.cos(theta), sin = Math.sin(theta);
            double[][] targets = new double[n][];
            for (int i = 0; i < n; i++) {
                double x = (doorsXZ.get(i)[0] - cx) * scale;
                double z = (doorsXZ.get(i)[1] - cz) * scale;
                targets[i] = new double[]{x * cos - z * sin, x * sin + z * cos};
            }
            Result r = new Attempt(targets, corridor, junctions, entrances, leafTolerance, span, random, attempt, deadline).run();
            if (r == null) {
                continue;
            }
            // Judge each attempt by the real acceptance metric (worst door pair after the best
            // rotation+scale fit), not raw per-door distance -- a uniform drift the fit absorbs is fine.
            double score = shapeScore(doorsXZ, r);
            if (best == null || score < bestScore) {
                best = r;
                bestScore = score;
            }
            if (bestScore <= GOOD_ENOUGH_PAIR_FRACTION) {
                break;
            }
        }
        return best;
    }

    /** Worst door-pair fraction after fitting; anything over the sqrt(2) scale cap counts as a miss. */
    static double shapeScore(List<double[]> doorsXZ, Result r) {
        List<double[]> exits = new ArrayList<>();
        for (Placed e : r.entranceByDoor()) {
            exits.add(new double[]{e.spawnF(), e.spawnL()});
        }
        double[] m = TunnelShapeMetric.evaluate(doorsXZ, exits);
        return m[1] > Math.sqrt(2) ? 1.0 + m[0] : m[0];
    }

    // ------------------------------------------------------------------------------------------
    // One attempt
    // ------------------------------------------------------------------------------------------

    private static final class Node {
        final int id;
        final boolean leaf;
        double f, l;
        Node parent;
        final List<Node> children = new ArrayList<>();
        final List<Node> neighbours = new ArrayList<>();

        Node(int id, boolean leaf, double f, double l) {
            this.id = id;
            this.leaf = leaf;
            this.f = f;
            this.l = l;
        }
    }

    private static final class Attempt {
        final double[][] targets;
        final List<Shape> corridor;
        final List<Shape> junctions;
        final List<Shape> entrances;
        final double leafTolerance;
        final double span;
        final Random random;
        final int attemptIndex;
        final Space space = new Space();
        final List<Open> leftovers = new ArrayList<>();
        final Placed[] entranceByDoor;
        final double[] doorErrors;
        final double entranceReach;
        final long deadline;
        /** Doors whose entrance is already placed -- every other door's target spot is kept clear. */
        final boolean[] routed;

        Attempt(double[][] targets, List<Shape> corridor, List<Shape> junctions, List<Shape> entrances,
                double leafTolerance, double span, Random random, int attemptIndex, long deadline) {
            this.deadline = deadline;
            this.targets = targets;
            this.corridor = corridor;
            this.junctions = junctions;
            this.entrances = entrances;
            this.leafTolerance = leafTolerance;
            this.span = span;
            this.random = random;
            this.attemptIndex = attemptIndex;
            this.entranceByDoor = new Placed[targets.length];
            this.doorErrors = new double[targets.length];
            double reach = 0;
            for (Shape s : entrances) {
                Pt p = s.points.get(0);
                reach = Math.max(reach, Math.abs(s.spawnF - p.f()) + Math.abs(s.spawnL - p.l()) + 1);
            }
            this.entranceReach = reach;
            this.routed = new boolean[targets.length];
        }

        Result run() {
            Node root = buildTree();
            // Root entrance: free placement, spawn on target, door facing toward its one child.
            Node first = root.children.get(0);
            Placed rootEntrance = bestFreeEntrance(root, first);
            space.add(rootEntrance);
            entranceByDoor[root.id] = rootEntrance;
            routed[root.id] = true;
            doorErrors[root.id] = Math.hypot(rootEntrance.spawnF() - root.f, rootEntrance.spawnL() - root.l);
            Open start = rootEntrance.openAt(rootEntrance.shape.points.get(0));
            if (!route(first, start)) {
                return null;
            }
            return new Result(space.all, entranceByDoor, leftovers, doorErrors, span);
        }

        // ---------------- topology ----------------

        Node buildTree() {
            int n = targets.length;
            List<Node> leaves = new ArrayList<>();
            List<Node> clusters = new ArrayList<>();
            List<double[]> clusterCentroid = new ArrayList<>();
            List<Integer> clusterSize = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Node leaf = new Node(i, true, targets[i][0], targets[i][1]);
                leaves.add(leaf);
                clusters.add(leaf);
                clusterCentroid.add(new double[]{targets[i][0], targets[i][1]});
                clusterSize.add(1);
            }
            int nextId = n;
            while (clusters.size() > 1) {
                int bi = 0, bj = 1;
                double bd = Double.MAX_VALUE;
                for (int i = 0; i < clusters.size(); i++) {
                    for (int j = i + 1; j < clusters.size(); j++) {
                        double d = Math.hypot(clusterCentroid.get(i)[0] - clusterCentroid.get(j)[0], clusterCentroid.get(i)[1] - clusterCentroid.get(j)[1]);
                        if (d < bd) {
                            bd = d;
                            bi = i;
                            bj = j;
                        }
                    }
                }
                Node a = clusters.get(bi);
                Node b = clusters.get(bj);
                int sa = clusterSize.get(bi), sb = clusterSize.get(bj);
                double[] ca = clusterCentroid.get(bi), cb = clusterCentroid.get(bj);
                double[] cm = {(ca[0] * sa + cb[0] * sb) / (sa + sb), (ca[1] * sa + cb[1] * sb) / (sa + sb)};
                Node m = new Node(nextId++, false, cm[0], cm[1]);
                link(m, a);
                link(m, b);
                clusters.remove(bj);
                clusterCentroid.remove(bj);
                clusterSize.remove(bj);
                clusters.remove(bi);
                clusterCentroid.remove(bi);
                clusterSize.remove(bi);
                clusters.add(m);
                clusterCentroid.add(cm);
                clusterSize.add(sa + sb);
            }
            // The last merge's node has degree 2 -- splice it out so every junction has degree 3.
            Node top = clusters.get(0);
            if (!top.leaf && top.neighbours.size() == 2) {
                Node a = top.neighbours.get(0);
                Node b = top.neighbours.get(1);
                a.neighbours.remove(top);
                b.neighbours.remove(top);
                a.neighbours.add(b);
                b.neighbours.add(a);
            }

            // Root at a door: the one farthest from the centre on the first attempt, random after.
            Node root;
            if (attemptIndex == 0) {
                root = leaves.get(0);
                double far = -1;
                for (Node leaf : leaves) {
                    double d = Math.hypot(leaf.f, leaf.l);
                    if (d > far) {
                        far = d;
                        root = leaf;
                    }
                }
            } else {
                root = leaves.get(random.nextInt(leaves.size()));
            }
            orient(root, null);

            List<Node> internal = new ArrayList<>();
            collectInternal(root, internal);
            // Rectilinear Steiner positions: coordinate-wise median of neighbours, iterated.
            for (int iter = 0; iter < 40; iter++) {
                for (Node u : internal) {
                    double[] fs = new double[u.neighbours.size()];
                    double[] ls = new double[u.neighbours.size()];
                    for (int i = 0; i < fs.length; i++) {
                        fs[i] = u.neighbours.get(i).f;
                        ls[i] = u.neighbours.get(i).l;
                    }
                    u.f = median(fs);
                    u.l = median(ls);
                }
            }
            // Keep junctions clear of the doors they feed.
            for (Node u : internal) {
                for (Node v : u.neighbours) {
                    if (!v.leaf) {
                        continue;
                    }
                    double d = Math.hypot(u.f - v.f, u.l - v.l);
                    if (d < MIN_FORK_LEAF_DISTANCE) {
                        double df, dl;
                        if (d > 0.5) {
                            df = (u.f - v.f) / d;
                            dl = (u.l - v.l) / d;
                        } else {
                            double ox = 0, oz = 0;
                            for (Node w : u.neighbours) {
                                if (w != v) {
                                    ox += w.f - v.f;
                                    oz += w.l - v.l;
                                }
                            }
                            double m = Math.max(0.0001, Math.hypot(ox, oz));
                            df = ox / m;
                            dl = oz / m;
                        }
                        u.f = v.f + df * MIN_FORK_LEAF_DISTANCE;
                        u.l = v.l + dl * MIN_FORK_LEAF_DISTANCE;
                    }
                }
            }
            contract(root);
            return root;
        }

        private static void link(Node a, Node b) {
            a.neighbours.add(b);
            b.neighbours.add(a);
        }

        private static void orient(Node u, Node parent) {
            u.parent = parent;
            u.children.clear();
            for (Node v : u.neighbours) {
                if (v != parent) {
                    u.children.add(v);
                    orient(v, u);
                }
            }
        }

        private static void collectInternal(Node u, List<Node> out) {
            if (!u.leaf) {
                out.add(u);
            }
            for (Node c : u.children) {
                collectInternal(c, out);
            }
        }

        private static double median(double[] v) {
            double[] s = v.clone();
            java.util.Arrays.sort(s);
            int m = s.length / 2;
            return s.length % 2 == 1 ? s[m] : (s[m - 1] + s[m]) / 2.0;
        }

        /** Merges a junction into its parent junction when they're very close and one piece with 4 exits can serve both. */
        private void contract(Node u) {
            boolean changed = true;
            while (changed && !u.leaf) {
                changed = false;
                for (Node c : new ArrayList<>(u.children)) {
                    if (!c.leaf && Math.hypot(c.f - u.f, c.l - u.l) < CONTRACT_DISTANCE
                            && u.children.size() - 1 + c.children.size() <= maxJunctionExits()) {
                        u.children.remove(c);
                        u.neighbours.remove(c);
                        for (Node g : c.children) {
                            g.parent = u;
                            g.neighbours.remove(c);
                            g.neighbours.add(u);
                            u.children.add(g);
                            u.neighbours.add(g);
                        }
                        changed = true;
                    }
                }
            }
            for (Node c : u.children) {
                contract(c);
            }
        }

        private int maxJunctionExits() {
            int m = 0;
            for (Shape s : junctions) {
                m = Math.max(m, s.points.size() - 1);
            }
            return m;
        }

        // ---------------- placement ----------------

        Placed bestFreeEntrance(Node root, Node toward) {
            double bestScore = Double.NEGATIVE_INFINITY;
            List<Placed> best = new ArrayList<>();
            for (Shape s : entrances) {
                Pt door = s.points.get(0);
                int of = (int) Math.round(root.f - s.spawnF);
                int ol = (int) Math.round(root.l - s.spawnL);
                Placed p = new Placed(s, of, ol, 0, null);
                double score = 0;
                if (door.facing() != null) {
                    double df = toward.f - (of + door.f());
                    double dl = toward.l - (ol + door.l());
                    double m = Math.max(0.0001, Math.hypot(df, dl));
                    score = (door.facing().getStepX() * df + door.facing().getStepZ() * dl) / m;
                }
                if (score > bestScore + 1e-9) {
                    bestScore = score;
                    best.clear();
                    best.add(p);
                } else if (Math.abs(score - bestScore) <= 1e-9) {
                    best.add(p);
                }
            }
            return best.get(random.nextInt(best.size()));
        }

        /** Grows the edge into {@code node} from {@code from}, then (for a junction) recurses into its children. */
        boolean route(Node node, Open from) {
            if (node.leaf) {
                Path path = search(from, node, null);
                if (path == null) {
                    debug("leaf " + node.id + " unreachable from (" + from.f() + "," + from.l() + ") target (" + Math.round(node.f) + "," + Math.round(node.l) + ")");
                    return false;
                }
                commit(path, from);
                entranceByDoor[node.id] = path.terminal;
                routed[node.id] = true;
                doorErrors[node.id] = path.error;
                return true;
            }
            List<Node> kids = new ArrayList<>(node.children);
            Path path = search(from, node, kids);
            if (path == null) {
                debug("junction with " + kids.size() + " kids unreachable from (" + from.f() + "," + from.l() + ") target (" + Math.round(node.f) + "," + Math.round(node.l) + ")");
                return false;
            }
            commit(path, from);
            // Route the farthest child first -- it has the least slack.
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < kids.size(); i++) {
                order.add(i);
            }
            Placed junction = path.terminal;
            order.sort((a, b) -> Double.compare(
                    Math.hypot(kids.get(b).f - junction.centerF(), kids.get(b).l - junction.centerL()),
                    Math.hypot(kids.get(a).f - junction.centerF(), kids.get(a).l - junction.centerL())));
            for (int i : order) {
                if (!route(kids.get(i), path.childExits.get(i))) {
                    return false;
                }
            }
            return true;
        }

        static void debug(String s) {
            if (Boolean.getBoolean("tunnel.debug")) {
                System.out.println("TUNNEL-DEBUG " + s);
            }
        }

        /** Commits {@code path}; {@code assigned} is the exit this edge was meant to start from -- if the
         *  search started from a different leftover stub instead, the two swap places. */
        void commit(Path path, Open assigned) {
            if (!path.seed.equals(assigned)) {
                leftovers.remove(path.seed);
                leftovers.add(assigned);
            }
            for (int i = 0; i < path.pieces.size(); i++) {
                Placed p = path.pieces.get(i);
                Pt continuation = path.exits.get(i);
                space.add(p);
                for (Pt pt : p.shape.points) {
                    if (pt != p.consumed && pt != continuation) {
                        leftovers.add(p.openAt(pt));
                    }
                }
            }
            Placed t = path.terminal;
            space.add(t);
            for (Pt pt : t.shape.points) {
                if (pt != t.consumed && (path.childExitPts == null || !path.childExitPts.contains(pt))) {
                    leftovers.add(t.openAt(pt));
                }
            }
        }

        // ---------------- search ----------------

        /** A routed edge: corridor pieces (each with the exit used to continue), then the terminal entrance/junction. */
        static final class Path {
            final List<Placed> pieces = new ArrayList<>();
            final List<Pt> exits = new ArrayList<>();
            Placed terminal;
            double error;
            List<Open> childExits;
            List<Pt> childExitPts;
            Open seed;
        }

        private static final class SNode {
            final Open frontier;
            final SNode parent;
            final Placed placed;
            final double g;
            final double priority;

            SNode(Open frontier, SNode parent, Placed placed, double g, double priority) {
                this.frontier = frontier;
                this.parent = parent;
                this.placed = placed;
                this.g = g;
                this.priority = priority;
            }
        }

        private record StateKey(int f, int l, int y, int facing, boolean connectorOwned) {
        }

        private record Terminal(Placed placed, double error, List<Open> childExits, List<Pt> childExitPts, double rank) {
        }

        Path search(Open start, Node node, List<Node> kids) {
            double tf = node.f, tl = node.l;
            double reach = kids == null ? entranceReach : 3.0;
            PriorityQueue<SNode> open = new PriorityQueue<>((a, b) -> Double.compare(a.priority, b.priority));
            Map<StateKey, Double> bestG = new HashMap<>();
            open.add(new SNode(start, null, null, 0, HEURISTIC_WEIGHT * h(start, tf, tl, reach)));
            // Any other still-open stub in the tunnel may also start this edge -- in a dense door cluster
            // the assigned junction exit can get walled in by an earlier branch, and a hard failure there
            // would throw away the whole attempt.
            for (Open seed : leftovers) {
                open.add(new SNode(seed, null, null, LEFTOVER_SEED_COST, LEFTOVER_SEED_COST + HEURISTIC_WEIGHT * h(seed, tf, tl, reach)));
            }
            SNode bestNode = null;
            Terminal bestTerminal = null;
            int expansions = 0;
            List<Placed> scratch = new ArrayList<>();
            while (!open.isEmpty() && expansions < MAX_EXPANSIONS_PER_EDGE
                    && (bestTerminal == null || (expansions & 63) != 0 || System.nanoTime() < deadline)) {
                SNode cur = open.poll();
                Open fr = cur.frontier;
                StateKey sk = new StateKey(fr.f(), fr.l(), fr.y(), fr.facing() == null ? -1 : fr.facing().ordinal(), fr.ownerType() == WyrldPrintType.CONNECTOR);
                Double seen = bestG.get(sk);
                if (seen != null && seen <= cur.g) {
                    continue;
                }
                bestG.put(sk, cur.g);
                expansions++;

                Terminal t = kids == null ? leafTerminal(fr, cur, tf, tl) : junctionTerminal(fr, cur, tf, tl, kids);
                if (t != null && (bestTerminal == null || t.rank() < bestTerminal.rank())) {
                    bestTerminal = t;
                    bestNode = cur;
                }
                if (bestTerminal != null) {
                    // Exact-enough terminal: stop. After SATISFICE_AFTER expansions, also accept one
                    // within twice the tolerance rather than burning the whole budget chasing the last
                    // cell or two (a real profile: ~8% of searches were doing exactly that).
                    double slack = expansions > SATISFICE_AFTER ? 2.0 : 1.0;
                    boolean good = kids == null ? bestTerminal.error() <= leafTolerance * slack
                            : bestTerminal.error() <= FORK_TOLERANCE * slack && bestTerminal.rank() < (FORK_TOLERANCE + 0.5) * slack;
                    if (good) {
                        break;
                    }
                }

                // Expand: corridor pieces (never a connector onto a connector).
                for (Shape s : corridor) {
                    if (fr.ownerType() == WyrldPrintType.CONNECTOR && s.record.type() == WyrldPrintType.CONNECTOR) {
                        continue;
                    }
                    scratch.clear();
                    attachments(fr, s, scratch);
                    for (Placed cand : scratch) {
                        if (collides(cand, cur)) {
                            continue;
                        }
                        double penalty = PIECE_PENALTY + STUB_PENALTY * (s.points.size() - 2);
                        penalty += reservedPenalty(cand, kids == null ? node.id : -1);
                        for (Pt exit : s.points) {
                            if (exit == cand.consumed) {
                                continue;
                            }
                            Open next = cand.openAt(exit);
                            double g = cur.g + Math.abs(next.f() - fr.f()) + Math.abs(next.l() - fr.l()) + penalty;
                            open.add(new SNode(next, cur, cand, g, g + HEURISTIC_WEIGHT * h(next, tf, tl, reach)));
                        }
                    }
                }
            }
            debug("search " + (kids == null ? "leaf" : "junction") + " expansions=" + expansions + " open=" + open.size() + " best=" + (bestTerminal == null ? "none" : String.format("%.1f", bestTerminal.rank())));
            if (bestTerminal == null) {
                return null;
            }
            Path path = new Path();
            List<SNode> chain = new ArrayList<>();
            for (SNode s = bestNode; s.parent != null; s = s.parent) {
                chain.add(s);
            }
            SNode rootNode = bestNode;
            while (rootNode.parent != null) {
                rootNode = rootNode.parent;
            }
            path.seed = rootNode.frontier;
            Collections.reverse(chain);
            for (SNode s : chain) {
                path.pieces.add(s.placed);
                path.exits.add(s.frontier.pt());
            }
            path.terminal = bestTerminal.placed();
            path.error = bestTerminal.error();
            path.childExits = bestTerminal.childExits();
            path.childExitPts = bestTerminal.childExitPts();
            return path;
        }

        /** A corridor piece crossing another not-yet-routed door's target spot would leave that door
         *  nowhere to go -- a real profile of the dense 16-door Production group showed exactly this
         *  (later doors stuck 5-10 cells off target). Soft, not forbidden, so a genuinely tight layout
         *  still routes. */
        private double reservedPenalty(Placed cand, int ownDoor) {
            double penalty = 0;
            for (int i = 0; i < targets.length; i++) {
                if (routed[i] || i == ownDoor) {
                    continue;
                }
                double df = Math.max(0, Math.max(cand.minF() - targets[i][0], targets[i][0] - cand.maxF()));
                double dl = Math.max(0, Math.max(cand.minL() - targets[i][1], targets[i][1] - cand.maxL()));
                if (df * df + dl * dl < RESERVE_RADIUS * RESERVE_RADIUS) {
                    penalty += RESERVE_PENALTY;
                }
            }
            return penalty;
        }

        private static double h(Open fr, double tf, double tl, double reach) {
            return Math.max(0, Math.abs(fr.f() - tf) + Math.abs(fr.l() - tl) - reach);
        }

        /** Against everything already committed, plus this search branch's own uncommitted pieces. */
        private boolean collides(Placed cand, SNode chain) {
            if (space.conflicts(cand)) {
                return true;
            }
            for (SNode s = chain; s != null && s.placed != null; s = s.parent) {
                if (s.placed != cand && s.placed.conflictsWith(cand)) {
                    return true;
                }
            }
            return false;
        }

        private Terminal leafTerminal(Open fr, SNode chain, double tf, double tl) {
            Terminal best = null;
            List<Placed> scratch = new ArrayList<>();
            for (Shape s : entrances) {
                scratch.clear();
                attachments(fr, s, scratch);
                for (Placed cand : scratch) {
                    double err = Math.hypot(cand.spawnF() - tf, cand.spawnL() - tl);
                    if (best != null && err >= best.error()) {
                        continue;
                    }
                    if (collides(cand, chain)) {
                        continue;
                    }
                    best = new Terminal(cand, err, null, null, err);
                }
            }
            return best;
        }

        private Terminal junctionTerminal(Open fr, SNode chain, double tf, double tl, List<Node> kids) {
            Terminal best = null;
            List<Placed> scratch = new ArrayList<>();
            for (Shape s : junctions) {
                if (s.points.size() - 1 < kids.size()) {
                    continue;
                }
                scratch.clear();
                attachments(fr, s, scratch);
                for (Placed cand : scratch) {
                    double err = Math.hypot(cand.centerF() - tf, cand.centerL() - tl);
                    if (err > FORK_TOLERANCE * 3) {
                        continue;
                    }
                    List<Pt> exits = new ArrayList<>();
                    for (Pt pt : s.points) {
                        if (pt != cand.consumed) {
                            exits.add(pt);
                        }
                    }
                    int[] assign = new int[kids.size()];
                    double alignment = bestAssignment(cand, exits, kids, assign);
                    // Rank: positional error plus a misalignment penalty (alignment is a sum of cosines, max = kids.size()).
                    double rank = err + 4.0 * (kids.size() - alignment);
                    if (best != null && rank >= best.rank()) {
                        continue;
                    }
                    if (collides(cand, chain)) {
                        continue;
                    }
                    List<Open> childExits = new ArrayList<>();
                    List<Pt> childPts = new ArrayList<>();
                    for (int i = 0; i < kids.size(); i++) {
                        Pt pt = exits.get(assign[i]);
                        childPts.add(pt);
                        childExits.add(cand.openAt(pt));
                    }
                    best = new Terminal(cand, err, childExits, childPts, rank);
                }
            }
            return best;
        }

        /** Brute-force best one-to-one assignment of kids to exits by summed cosine alignment. */
        private static double bestAssignment(Placed cand, List<Pt> exits, List<Node> kids, int[] out) {
            int k = kids.size();
            int e = exits.size();
            double[][] score = new double[k][e];
            for (int i = 0; i < k; i++) {
                for (int j = 0; j < e; j++) {
                    Pt pt = exits.get(j);
                    if (pt.facing() == null) {
                        score[i][j] = 0;
                        continue;
                    }
                    double df = kids.get(i).f - (cand.of + pt.f());
                    double dl = kids.get(i).l - (cand.ol + pt.l());
                    double m = Math.max(0.0001, Math.hypot(df, dl));
                    score[i][j] = (pt.facing().getStepX() * df + pt.facing().getStepZ() * dl) / m;
                }
            }
            double[] best = {Double.NEGATIVE_INFINITY};
            permute(score, 0, new boolean[e], new int[k], out, 0, best);
            return best[0];
        }

        private static void permute(double[][] score, int i, boolean[] used, int[] cur, int[] out, double acc, double[] best) {
            if (i == score.length) {
                if (acc > best[0]) {
                    best[0] = acc;
                    System.arraycopy(cur, 0, out, 0, cur.length);
                }
                return;
            }
            for (int j = 0; j < used.length; j++) {
                if (!used[j]) {
                    used[j] = true;
                    cur[i] = j;
                    permute(score, i + 1, used, cur, out, acc + score[i][j], best);
                    used[j] = false;
                }
            }
        }
    }
}
