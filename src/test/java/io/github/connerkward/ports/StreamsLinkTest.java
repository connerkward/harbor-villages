// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** MM-D601: a port town refuses a site where Streams Reflowing will carve a river under a building or a street; the water side is not checked. */
class StreamsLinkTest {
    /** A channel running north-south along x = 40..42. */
    private static boolean river(int x, int z) { return x >= 40 && x <= 42; }

    @Test void buildingClearOfTheRiverPasses() {
        assertNull(StreamsLink.landOnChannel(List.of(new int[]{0, 0, 30, 20}), List.of(), StreamsLink.PAD, StreamsLinkTest::river));
    }

    @Test void buildingOnTheRiverIsRefused() {
        assertEquals("40,-2", StreamsLink.landOnChannel(List.of(new int[]{35, 0, 45, 10}), List.of(), StreamsLink.PAD, StreamsLinkTest::river));
    }

    @Test void padCountsAroundTheFootprint() {
        // footprint ends at x 38; grown by 2 it reaches the channel at x 40
        assertNotNull(StreamsLink.landOnChannel(List.of(new int[]{30, 0, 38, 10}), List.of(), 2, StreamsLinkTest::river));
        assertNull(StreamsLink.landOnChannel(List.of(new int[]{30, 0, 37, 10}), List.of(), 2, StreamsLinkTest::river));
    }

    @Test void streetCellOnTheRiverIsRefused() {
        assertEquals("41,5", StreamsLink.landOnChannel(List.of(), List.of(new int[]{10, 64, 5, 41, 64, 5}), 2, StreamsLinkTest::river));
        assertNull(StreamsLink.landOnChannel(List.of(), List.of(new int[]{10, 64, 5, 39, 64, 5}), 2, StreamsLinkTest::river));
    }

    @Test void withoutStreamsNothingIsAChannel() {
        assertFalse(StreamsLink.channel(41, 5));   // unit tests run without SR loaded
    }
}
