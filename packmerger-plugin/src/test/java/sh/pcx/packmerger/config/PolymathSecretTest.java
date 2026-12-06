package sh.pcx.packmerger.config;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PolymathSecretTest {

    private final List<String> warnings = new ArrayList<>();

    private String resolve(String raw, Map<String, String> env) {
        return ConfigManager.resolvePolymathSecret(raw, env::get, warnings::add);
    }

    @Test
    void environmentVariablesAreSubstituted() {
        assertEquals("s3cr3t", resolve("${POLYMATH_SECRET}", Map.of("POLYMATH_SECRET", "s3cr3t")));
        assertEquals("pre-s3cr3t-post", resolve("pre-${POLYMATH_SECRET}-post", Map.of("POLYMATH_SECRET", "s3cr3t")));
        assertTrue(warnings.isEmpty());
    }

    @Test
    void aLiteralSecretIsKept() {
        assertEquals("plain", resolve("plain", Map.of()));
        assertEquals("", resolve("", Map.of()));
    }

    @Test
    void anUnsetVariableIsReportedAndResolvesToNoSecret() {
        assertEquals("", resolve("${MISSING_SECRET}", Map.of()));
        assertEquals(List.of("upload.polymath.secret refers to environment variable MISSING_SECRET, which is not set"),
                warnings);
    }
}
