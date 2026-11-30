package com.github.cerealklla.tinywyrlds.wyrldprint.generate;

import java.util.List;

/**
 * How faithfully a Tunnel's underground exits reproduce its real-world door layout -- the explicit
 * acceptance metric agreed 2026-11-30 ("scale does not matter... never exceed 2x the area"; a door
 * pair more than 5% off is a failure). Shared by the offline accuracy harness and the
 * {@code /tinywyrlds tunnel testgen} dev command so both measure exactly the same thing.
 *
 * <p>The generated positions are fitted to the real ones with the best rotation + uniform scale +
 * translation (least squares, complex-number form) -- never a mirror, since a mirror turns
 * north-east into north-west. The result is the worst door pair's leftover offset after that fit,
 * as a fraction of the generated layout's span, plus the fitted scale (area ratio = scale^2).
 */
public final class TunnelShapeMetric {

    private TunnelShapeMetric() {
    }

    /** @param real real-world door (x, z), @param generated each door's underground exit (x, z), same order.
     *  @return {@code {worstPairFraction, fittedScale}}. */
    public static double[] evaluate(List<double[]> real, List<double[]> generated) {
        int n = real.size();
        double rcx = 0, rcz = 0, gcx = 0, gcz = 0;
        for (int i = 0; i < n; i++) {
            rcx += real.get(i)[0];
            rcz += real.get(i)[1];
            gcx += generated.get(i)[0];
            gcz += generated.get(i)[1];
        }
        rcx /= n;
        rcz /= n;
        gcx /= n;
        gcz /= n;
        double numRe = 0, numIm = 0, den = 0;
        for (int i = 0; i < n; i++) {
            double dx = real.get(i)[0] - rcx, dz = real.get(i)[1] - rcz;
            double gx = generated.get(i)[0] - gcx, gz = generated.get(i)[1] - gcz;
            numRe += gx * dx + gz * dz;
            numIm += gz * dx - gx * dz;
            den += dx * dx + dz * dz;
        }
        if (den <= 0) {
            return new double[]{0, 0};
        }
        double are = numRe / den, aim = numIm / den;
        double scale = Math.hypot(are, aim);
        double realSpan = 0;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                realSpan = Math.max(realSpan, Math.hypot(real.get(i)[0] - real.get(j)[0], real.get(i)[1] - real.get(j)[1]));
            }
        }
        double genSpan = Math.max(1e-9, scale * realSpan);
        double worst = 0;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                double dx = real.get(i)[0] - real.get(j)[0], dz = real.get(i)[1] - real.get(j)[1];
                double px = are * dx - aim * dz, pz = are * dz + aim * dx;
                double gx = generated.get(i)[0] - generated.get(j)[0], gz = generated.get(i)[1] - generated.get(j)[1];
                worst = Math.max(worst, Math.hypot(gx - px, gz - pz) / genSpan);
            }
        }
        return new double[]{worst, scale};
    }
}
