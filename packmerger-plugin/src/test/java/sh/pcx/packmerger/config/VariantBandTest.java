package sh.pcx.packmerger.config;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VariantBandTest {

    @Test
    void parsesRangesAndSingleProtocols() {
        assertEquals(new VariantBand("legacy", 763, 765, 15), VariantBand.parse("legacy", "763-765", 15));
        assertEquals(new VariantBand("one", 767, 767, 34), VariantBand.parse("one", " 767 ", 34));
        assertEquals(new VariantBand("sp_ace", 763, 765, 15), VariantBand.parse("sp_ace", "763 - 765", 15));
    }

    @Test
    void rejectsInvalidEntriesWithTheReason() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> VariantBand.parse("a b", "763", 15))
                .getMessage().contains("name"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> VariantBand.parse("x", "", 15))
                .getMessage().contains("missing"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> VariantBand.parse("x", "abc", 15))
                .getMessage().contains("range"));
        assertThrows(IllegalArgumentException.class, () -> VariantBand.parse("x", "765-763", 15));
        assertThrows(IllegalArgumentException.class, () -> VariantBand.parse("x", "-5", 15));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> VariantBand.parse("x", "763", 0))
                .getMessage().contains("pack-format"));
    }

    @Test
    void overlappingBandsAreDroppedWithAWarning() {
        List<String> warnings = new ArrayList<>();
        List<VariantBand> kept = VariantBand.withoutOverlaps(List.of(
                VariantBand.parse("a", "763-765", 15),
                VariantBand.parse("b", "765-766", 32),
                VariantBand.parse("c", "767", 34)), warnings::add);
        assertEquals(List.of("a", "c"), kept.stream().map(VariantBand::name).toList());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("distribution.variants.b overlaps 'a'"), warnings.get(0));
    }
}
