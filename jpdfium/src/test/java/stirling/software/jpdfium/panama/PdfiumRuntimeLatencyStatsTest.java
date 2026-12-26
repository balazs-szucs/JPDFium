package stirling.software.jpdfium.panama;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Isolated
class PdfiumRuntimeLatencyStatsTest {

    @Test
    void emptyHistogramReportsZeros() {
        PdfiumRuntime.LatencyHistogram histogram = new PdfiumRuntime.LatencyHistogram();

        assertEquals(0, histogram.max());
        assertEquals(0, histogram.percentile(0.50));
        assertEquals(0, histogram.percentile(0.95));
        assertEquals(0, histogram.percentile(0.99));
        assertArrayEquals(new long[PdfiumRuntime.LatencyHistogram.BUCKET_COUNT],
                histogram.snapshot());
    }

    @Test
    void bucketBoundariesCoverExactLowValuesSubOctavesAndClamp() {
        assertEquals(0, PdfiumRuntime.LatencyHistogram.bucketIndex(0));
        assertEquals(0, PdfiumRuntime.LatencyHistogram.bucketIndex(-1));
        assertEquals(1, PdfiumRuntime.LatencyHistogram.bucketIndex(1));
        assertEquals(2, PdfiumRuntime.LatencyHistogram.bucketIndex(2));
        assertEquals(3, PdfiumRuntime.LatencyHistogram.bucketIndex(3));
        assertEquals(4, PdfiumRuntime.LatencyHistogram.bucketIndex(4));
        assertEquals(7, PdfiumRuntime.LatencyHistogram.bucketIndex(7));
        assertEquals(8, PdfiumRuntime.LatencyHistogram.bucketIndex(8));
        assertEquals(8, PdfiumRuntime.LatencyHistogram.bucketIndex(9));
        assertEquals(9, PdfiumRuntime.LatencyHistogram.bucketIndex(10));
        assertEquals(11, PdfiumRuntime.LatencyHistogram.bucketIndex(15));
        assertEquals(152, PdfiumRuntime.LatencyHistogram.bucketIndex(1L << 39));
        assertEquals(155, PdfiumRuntime.LatencyHistogram.bucketIndex((1L << 40) - 1));
        assertEquals(155, PdfiumRuntime.LatencyHistogram.bucketIndex(1L << 40));
        assertEquals(155, PdfiumRuntime.LatencyHistogram.bucketIndex(Long.MAX_VALUE));
        assertEquals(156, PdfiumRuntime.LatencyHistogram.BUCKET_COUNT);

        // Verify at most 25% upper-bound quantization error across ranges.
        long[] probes = {10, 123, 1_000, 12_345, 1_234_567, 50_000_000, 5_000_000_000L};
        for (long sample : probes) {
            long upper = PdfiumRuntime.LatencyHistogram.bucketUpperBound(
                    PdfiumRuntime.LatencyHistogram.bucketIndex(sample));
            assertTrue(upper >= sample, "upper bound must cover sample " + sample);
            assertTrue(upper <= sample + (sample / 4) + 1,
                    "quantization error > 25% for " + sample + ": upper=" + upper);
        }

        PdfiumRuntime.LatencyHistogram histogram = new PdfiumRuntime.LatencyHistogram();
        histogram.record(0);
        histogram.record(1);
        histogram.record(8);
        histogram.record(9);
        histogram.record(1L << 40);

        long[] buckets = histogram.snapshot();
        assertEquals(1, buckets[0]);
        assertEquals(1, buckets[1]);
        assertEquals(2, buckets[8]);
        assertEquals(1, buckets[155]);
        assertEquals(1L << 40, histogram.max());
        assertEquals((1L << 40) - 1, histogram.percentile(0.99));
    }

    @Test
    void maxTracksLargestSampleOutOfOrder() {
        PdfiumRuntime.LatencyHistogram histogram = new PdfiumRuntime.LatencyHistogram();
        histogram.record(500);
        histogram.record(100_000);
        histogram.record(42);

        assertEquals(100_000, histogram.max());
    }

    @Test
    void bimodalDistributionExposesSpikeAtP999WhileP99AndAverageHideIt() {
        PdfiumRuntime.LatencyHistogram histogram = new PdfiumRuntime.LatencyHistogram();
        long fast = 1_000;
        long spike = 1_000_000_000;
        for (int i = 0; i < 999; i++) {
            histogram.record(fast);
        }
        histogram.record(spike);

        long fastUpper = PdfiumRuntime.LatencyHistogram.bucketUpperBound(
                PdfiumRuntime.LatencyHistogram.bucketIndex(fast));
        long spikeUpper = PdfiumRuntime.LatencyHistogram.bucketUpperBound(
                PdfiumRuntime.LatencyHistogram.bucketIndex(spike));

        assertEquals(fastUpper, histogram.percentile(0.50));
        assertEquals(fastUpper, histogram.percentile(0.95));
        assertEquals(fastUpper, histogram.percentile(0.99));
        assertEquals(spikeUpper, histogram.percentile(0.999));

        long average = (999 * fast + spike) / 1000;
        assertTrue(average < spike / 100, "average hides the 1-in-1000 spike");
        assertEquals(spike, histogram.max());
    }

    @Test
    void drainResetsWindowBucketsAndMax() {
        PdfiumRuntime.LatencyHistogram histogram = new PdfiumRuntime.LatencyHistogram();
        histogram.record(500_000);
        long[] drained = histogram.drainBuckets();
        long drainedMax = histogram.drainMax();

        assertEquals(500_000, drainedMax);
        assertEquals(1, drained[PdfiumRuntime.LatencyHistogram.bucketIndex(500_000)]);
        assertEquals(0, histogram.max());
        assertEquals(0, histogram.percentile(0.999));
        assertArrayEquals(new long[PdfiumRuntime.LatencyHistogram.BUCKET_COUNT],
                histogram.snapshot());
    }

    @Test
    void guardLatencyStatsDefensivelyCopiesBuckets() {
        long[] wait = new long[PdfiumRuntime.LatencyHistogram.BUCKET_COUNT];
        long[] hold = new long[PdfiumRuntime.LatencyHistogram.BUCKET_COUNT];
        wait[1] = 3;
        hold[2] = 4;
        PdfiumRuntime.GuardLatencyStats stats = new PdfiumRuntime.GuardLatencyStats(
                10, 20, 30, 40, 50, 1, 2, 3, 4, 5, 6, 7, 8, wait, hold);

        wait[1] = 99;
        hold[2] = 99;
        assertEquals(3, stats.waitBuckets()[1], "constructor must copy inputs");
        assertEquals(4, stats.holdBuckets()[2], "constructor must copy inputs");

        long[] exposedWait = stats.waitBuckets();
        long[] exposedHold = stats.holdBuckets();
        assertNotSame(exposedWait, stats.waitBuckets());
        assertNotSame(exposedHold, stats.holdBuckets());
        exposedWait[1] = 77;
        exposedHold[2] = 88;
        assertEquals(3, stats.waitBuckets()[1], "accessor must copy out");
        assertEquals(4, stats.holdBuckets()[2], "accessor must copy out");
    }

    @Test
    void runtimeLatencyStatsCoheresWithGuardStatsAndDrain() {
        PdfiumRuntime.GuardStats before = PdfiumRuntime.stats();
        PdfiumRuntime.GuardLatencyStats beforeLatency = PdfiumRuntime.latencyStats();

        assertEquals("ok", PdfiumRuntime.execute(() -> "ok"));

        PdfiumRuntime.GuardStats after = PdfiumRuntime.stats();
        PdfiumRuntime.GuardLatencyStats afterLatency = PdfiumRuntime.latencyStats();
        assertEquals(after.acquisitions(), afterLatency.acquisitions());
        assertEquals(after.waitNanos(), afterLatency.waitNanos());
        assertEquals(after.holdNanos(), afterLatency.holdNanos());
        assertEquals(before.acquisitions() + 1, after.acquisitions());
        assertTrue(afterLatency.maxWaitNanos() >= beforeLatency.maxWaitNanos());
        assertTrue(afterLatency.maxHoldNanos() >= beforeLatency.maxHoldNanos());
        assertTrue(afterLatency.waitP50Nanos() >= 0);
        assertTrue(afterLatency.waitP95Nanos() >= afterLatency.waitP50Nanos());
        assertTrue(afterLatency.waitP99Nanos() >= afterLatency.waitP95Nanos());
        assertTrue(afterLatency.waitP999Nanos() >= afterLatency.waitP99Nanos());
        assertTrue(afterLatency.holdP50Nanos() >= 0);
        assertTrue(afterLatency.holdP95Nanos() >= afterLatency.holdP50Nanos());
        assertTrue(afterLatency.holdP99Nanos() >= afterLatency.holdP95Nanos());
        assertTrue(afterLatency.holdP999Nanos() >= afterLatency.holdP99Nanos());
        assertEquals(PdfiumRuntime.LatencyHistogram.BUCKET_COUNT,
                afterLatency.waitBuckets().length);
        assertEquals(PdfiumRuntime.LatencyHistogram.BUCKET_COUNT,
                afterLatency.holdBuckets().length);

        long[] mutated = afterLatency.waitBuckets();
        mutated[0] = Long.MAX_VALUE;
        assertNotEquals(Long.MAX_VALUE, PdfiumRuntime.latencyStats().waitBuckets()[0]);

        PdfiumRuntime.GuardLatencyStats drained = PdfiumRuntime.drainLatencyStats();
        assertEquals(after.acquisitions(), drained.acquisitions());
        assertEquals(0, PdfiumRuntime.latencyStats().maxWaitNanos());
    }
}
