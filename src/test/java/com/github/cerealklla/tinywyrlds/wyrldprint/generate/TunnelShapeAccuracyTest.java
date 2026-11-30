package com.github.cerealklla.tinywyrlds.wyrldprint.generate;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.github.cerealklla.tinywyrlds.wyrldprint.WyrldPrintRecord;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

/**
 * Offline accuracy harness for multi-door Tunnel layouts (2026-11-30). Drives the real production
 * planner ({@link ShapedTunnelPlanner}) with the real WyrldPrints saved on Production (copied into
 * {@code src/test/resources/tunnelprints}) and the real door groups placed on Production, plus
 * random layouts.
 *
 * <p><b>Metric</b> (explicit user spec: scale and compass don't matter, area never more than 2x):
 * the generated exit (spawn) positions are fitted to the real door positions with the best
 * rotation + uniform scale + translation (no mirroring -- a mirror would swap north-east for
 * north-west). A generation passes only if every door pair's relative offset is within
 * {@link #MAX_PAIR_ERROR} of the generated layout's span after that fit, and the fitted scale is at
 * most {@code sqrt(2)} (area at most 2x). A layout passes if at least {@link #REQUIRED_PASS_RATE}
 * of its generations pass.
 */
class TunnelShapeAccuracyTest {

    static final double MAX_PAIR_ERROR = 0.05;
    static final double REQUIRED_PASS_RATE = 0.95;
    static final List<String> SEWER_TAGS = List.of("Human", "WellLit", "CitySewer");

    /** Every tunnel door group found on Production on 2026-11-30 (x, y, z per door). */
    static final String[] PRODUCTION_GROUPS = {
            "-1625,81,-342;-1593,96,-297",
            "-2057,117,-245;-2059,111,-184;-2057,109,-217;-1998,64,-209;-2097,117,-209;-2114,116,-198;-2005,63,-190;-2097,117,-198;-2077,115,-197;-2065,106,-197;-2046,106,-186;-2076,112,-184;-2106,116,-198;-2047,105,-195;-2063,111,-173;-2114,116,-208",
            "-2679,64,1139;-2696,65,1149;-2700,65,1140;-2677,66,1159;-2633,72,1199;-2645,72,1192;-2624,74,1127;-2672,65,1129;-2624,71,1142",
            "-488,64,717;-477,69,730;-454,64,761;-494,68,746;-490,64,707;-485,69,743",
            "-5690,119,-2606;-5711,112,-2586;-5650,106,-2623;-5704,117,-2619",
            "-841,66,717;-867,65,735;-897,65,735;-900,64,765",
            "1390,74,-403;1406,73,-442;1441,80,-384;1426,74,-437;1403,75,-406;1395,83,-383;1407,88,-375",
            "265,63,599;248,63,625;205,63,600;257,63,599;240,63,649;221,63,606;195,63,604",
            "600,100,273;574,89,292;545,89,317;557,91,317",
    };

    static List<WyrldPrintRecord> loadPrints() throws Exception {
        Path root = Path.of(System.getProperty("tunnel.prints", "src/test/resources/tunnelprints"));
        List<WyrldPrintRecord> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                out.add(WyrldPrintRecord.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(Files.readString(p))).getOrThrow());
            }
        }
        return out;
    }

    static List<WyrldPrintRecord> withTags(List<WyrldPrintRecord> all, List<String> tags) {
        return all.stream().filter(r -> r.tags().containsAll(tags)).toList();
    }

    static List<double[]> parseGroup(String group) {
        List<double[]> out = new ArrayList<>();
        for (String door : group.split(";")) {
            String[] c = door.split(",");
            out.add(new double[]{Double.parseDouble(c[0]), Double.parseDouble(c[2])});
        }
        return out;
    }

    /** @return {worstPairError, fittedScale}, or null if the generation failed outright. */
    static double[] evaluate(List<double[]> real, ShapedTunnelPlanner.Result result) {
        if (result == null) {
            return null;
        }
        assertValid(result);
        int n = real.size();
        List<double[]> gen = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ShapedTunnelPlanner.Placed e = result.entranceByDoor()[i];
            if (e == null) {
                return null;
            }
            gen.add(new double[]{e.spawnF(), e.spawnL()});
        }
        return TunnelShapeMetric.evaluate(real, gen);
    }

    /** Structural sanity: no two pieces clash, and exactly one free-placed (root) piece. */
    static void assertValid(ShapedTunnelPlanner.Result result) {
        List<ShapedTunnelPlanner.Placed> all = result.placed();
        int roots = 0;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).consumed == null) {
                roots++;
            }
            for (int j = i + 1; j < all.size(); j++) {
                assertTrue(!all.get(i).conflictsWith(all.get(j)), "pieces " + i + " and " + j + " clash");
            }
        }
        assertTrue(roots == 1, "expected exactly one root piece, got " + roots);
    }

    record LayoutStats(int runs, int passes, int failures, double meanWorst, double maxWorst, double maxScale, long millis,
                       long maxMillis, double meanPieces, double meanStubs) {
        double passRate() {
            return passes / (double) runs;
        }
    }

    static LayoutStats run(List<WyrldPrintRecord> prints, List<double[]> doors, int runs, long seed) {
        Random random = new Random(seed);
        int passes = 0, failures = 0;
        double sumWorst = 0, maxWorst = 0, maxScale = 0;
        long t0 = System.currentTimeMillis();
        long maxMillis = 0;
        double pieces = 0, stubs = 0;
        for (int r = 0; r < runs; r++) {
            long g0 = System.nanoTime();
            ShapedTunnelPlanner.Result result = ShapedTunnelPlanner.plan(prints, doors, random);
            maxMillis = Math.max(maxMillis, (System.nanoTime() - g0) / 1_000_000);
            if (result != null) {
                pieces += result.placed().size();
                stubs += result.leftovers().size();
            }
            double[] eval = evaluate(doors, result);
            if (eval == null) {
                failures++;
                continue;
            }
            sumWorst += eval[0];
            maxWorst = Math.max(maxWorst, eval[0]);
            maxScale = Math.max(maxScale, eval[1]);
            if (eval[0] <= MAX_PAIR_ERROR && eval[1] <= Math.sqrt(2)) {
                passes++;
            }
        }
        int ok = runs - failures;
        return new LayoutStats(runs, passes, failures, ok == 0 ? Double.NaN : sumWorst / ok, maxWorst, maxScale, System.currentTimeMillis() - t0,
                maxMillis, ok == 0 ? 0 : pieces / ok, ok == 0 ? 0 : stubs / ok);
    }

    static double span(List<double[]> d) {
        double m = 0;
        for (int i = 0; i < d.size(); i++) {
            for (int j = i + 1; j < d.size(); j++) {
                m = Math.max(m, Math.hypot(d.get(i)[0] - d.get(j)[0], d.get(i)[1] - d.get(j)[1]));
            }
        }
        return m;
    }

    static double closestPair(List<double[]> d) {
        double m = Double.MAX_VALUE;
        for (int i = 0; i < d.size(); i++) {
            for (int j = i + 1; j < d.size(); j++) {
                m = Math.min(m, Math.hypot(d.get(i)[0] - d.get(j)[0], d.get(i)[1] - d.get(j)[1]));
            }
        }
        return m;
    }

    static List<double[]> randomLayout(Random random) {
        // 2-16 doors (Production already has a 16-door group) over a 20-400 block square, with an
        // occasional near-collinear "street" layout -- a stress mix, not just the comfortable middle.
        int n = 2 + random.nextInt(15);
        double side = 20 + random.nextDouble() * 380;
        double squash = random.nextDouble() < 0.2 ? 0.08 : 1.0;
        List<double[]> doors = new ArrayList<>();
        int guard = 0;
        while (doors.size() < n && guard++ < 10000) {
            double[] c = {random.nextDouble() * side, random.nextDouble() * side * squash};
            boolean ok = true;
            for (double[] d : doors) {
                if (Math.hypot(c[0] - d[0], c[1] - d[1]) < 7) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                doors.add(c);
            }
        }
        return doors;
    }

    /** Writes one generated layout per Production group as JSON (real doors, every piece's
     *  footprint, each door's exit) for visual review -- only when {@code -Ptunnel.dump=<file>}. */
    @Test
    void dumpLayoutsForReview() throws Exception {
        String out = System.getProperty("tunnel.dump");
        if (out == null || out.isEmpty()) {
            return;
        }
        List<WyrldPrintRecord> prints = withTags(loadPrints(), SEWER_TAGS);
        StringBuilder json = new StringBuilder("[");
        for (int g = 0; g < PRODUCTION_GROUPS.length; g++) {
            List<double[]> doors = parseGroup(PRODUCTION_GROUPS[g]);
            ShapedTunnelPlanner.Result r = ShapedTunnelPlanner.plan(prints, doors, new Random(7 + g));
            double[] eval = evaluate(doors, r);
            json.append(g == 0 ? "" : ",").append("{\"group\":").append(g)
                    .append(",\"worst\":").append(eval[0]).append(",\"scale\":").append(eval[1]).append(",\"doors\":[");
            for (int i = 0; i < doors.size(); i++) {
                json.append(i == 0 ? "" : ",").append("[").append(doors.get(i)[0]).append(",").append(doors.get(i)[1]).append("]");
            }
            json.append("],\"exits\":[");
            for (int i = 0; i < doors.size(); i++) {
                ShapedTunnelPlanner.Placed e = r.entranceByDoor()[i];
                json.append(i == 0 ? "" : ",").append("[").append(e.spawnF()).append(",").append(e.spawnL()).append("]");
            }
            json.append("],\"pieces\":[");
            for (int i = 0; i < r.placed().size(); i++) {
                ShapedTunnelPlanner.Placed p = r.placed().get(i);
                json.append(i == 0 ? "" : ",").append("[").append(p.minF()).append(",").append(p.minL()).append(",")
                        .append(p.maxF()).append(",").append(p.maxL()).append(",\"").append(p.shape.record.type().name()).append("\",")
                        .append(p.shape.points.size()).append("]");
            }
            json.append("],\"stubs\":[");
            for (int i = 0; i < r.leftovers().size(); i++) {
                ShapedTunnelPlanner.Open o = r.leftovers().get(i);
                json.append(i == 0 ? "" : ",").append("[").append(o.f()).append(",").append(o.l()).append("]");
            }
            json.append("]}");
        }
        json.append("]");
        Files.writeString(Path.of(out), json.toString());
    }

    @Test
    void productionDoorGroupsKeepTheirShape() throws Exception {
        List<WyrldPrintRecord> prints = withTags(loadPrints(), SEWER_TAGS);
        int runs = Integer.getInteger("tunnel.runs", 40);
        boolean allPass = true;
        StringBuilder report = new StringBuilder("\nTUNNEL-ACCURACY production groups (" + runs + " runs each)\n");
        for (int g = 0; g < PRODUCTION_GROUPS.length; g++) {
            if (Integer.getInteger("tunnel.only", -1) >= 0 && Integer.getInteger("tunnel.only") != g) {
                continue;
            }
            List<double[]> doors = parseGroup(PRODUCTION_GROUPS[g]);
            LayoutStats s = run(prints, doors, runs, 1000 + g);
            allPass &= s.passRate() >= REQUIRED_PASS_RATE;
            report.append(String.format("  group %d (%2d doors): pass %5.1f%%  failed-to-generate %d  mean worst %.3f  max worst %.3f  max scale %.2f  avg %d ms, max %d ms  pieces %.0f  sealed stubs %.0f%n",
                    g, doors.size(), 100 * s.passRate(), s.failures(), s.meanWorst(), s.maxWorst(), s.maxScale(), s.millis() / s.runs(), s.maxMillis(), s.meanPieces(), s.meanStubs()));
        }
        System.out.println(report);
        assertTrue(allPass, report.toString());
    }

    @Test
    void randomDoorLayoutsKeepTheirShape() throws Exception {
        List<WyrldPrintRecord> prints = withTags(loadPrints(), SEWER_TAGS);
        int layouts = Integer.getInteger("tunnel.layouts", 60);
        int runs = Integer.getInteger("tunnel.layoutRuns", 10);
        Random random = new Random(42);
        int layoutPasses = 0;
        int totalRuns = 0, totalPasses = 0, totalFailures = 0;
        StringBuilder worst = new StringBuilder();
        for (int i = 0; i < layouts; i++) {
            List<double[]> doors = randomLayout(random);
            LayoutStats s = run(prints, doors, runs, 5000 + i);
            totalRuns += s.runs();
            totalPasses += s.passes();
            totalFailures += s.failures();
            if (s.passRate() >= REQUIRED_PASS_RATE) {
                layoutPasses++;
            } else {
                worst.append(String.format("    layout %d (%d doors, span %.0f, closest pair %.1f): pass %.0f%%, failed %d, max worst %.3f%n",
                        i, doors.size(), span(doors), closestPair(doors), 100 * s.passRate(), s.failures(), s.maxWorst()));
            }
        }
        String report = String.format("%nTUNNEL-ACCURACY random layouts: %d/%d layouts pass; %d/%d generations pass (%.1f%%), %d failed to generate%n%s",
                layoutPasses, layouts, totalPasses, totalRuns, 100.0 * totalPasses / totalRuns, totalFailures, worst);
        System.out.println(report);
        assertTrue(totalPasses >= REQUIRED_PASS_RATE * totalRuns, report);
    }
}
