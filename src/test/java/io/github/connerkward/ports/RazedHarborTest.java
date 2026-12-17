package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import io.github.connerkward.tradewindlib.RazedTowns;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** MM-D538: the harbor villages' flag gates the shared razed-village feature for their structures. */
class RazedHarborTest {
    @AfterEach void reset() { RazedTowns.overrideSettings(null); }

    private void share1() {
        RazedTowns.overrideSettings(new RazedTowns.Settings() {
            public boolean master() { return true; }
            public double share() { return 1.0; }
            public Pattern ids() { return Pattern.compile(".*"); }
            public double camp() { return 0; }
            public double portFactor() { return 1.0; }   // lib 0.6.0+ razes port towns less by default; this test is about the owner flag
        });
    }

    @Test void flagOnRazesHarborVillages() {
        share1();
        RazedTowns.registerOwner("tradewind_harbor_villages:", () -> true);
        assertTrue(RazedTowns.isRazedStart(5L, 2, 2, "tradewind_harbor_villages:port_town"));
    }

    @Test void flagOffLeavesThemIntact() {
        share1();
        RazedTowns.registerOwner("tradewind_harbor_villages:", () -> false);
        assertFalse(RazedTowns.isRazedStart(5L, 2, 2, "tradewind_harbor_villages:port_town"));
    }
}
