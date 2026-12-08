package sh.pcx.packmerger.pcxapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Reading the service's answers on Gson, strictly: anything that is not JSON is refused. */
class JsonTest {

    @Test
    void objectsArraysAndScalarsAreRead() {
        Object value = Json.parse(" {\"a\": [1, 2.5, -3e2], \"b\": {\"c\": true, \"d\": null}, \"e\": \"x\\ny\\u00e9\\\"\"} ");
        Map<?, ?> root = (Map<?, ?>) value;
        assertEquals(List.of(1.0, 2.5, -300.0), root.get("a"));
        assertEquals(Boolean.TRUE, ((Map<?, ?>) root.get("b")).get("c"));
        assertNull(((Map<?, ?>) root.get("b")).get("d"));
        assertEquals("x\nyé\"", root.get("e"));
    }

    @Test
    void anythingButJsonIsRefused() {
        for (String bad : new String[] {"", "<html>", "{\"a\":1", "{\"a\" 1}", "[1,]", "{} x", "\"open", "tru"}) {
            assertThrows(IllegalArgumentException.class, () -> Json.parse(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> Json.parse(null));
    }

    @Test
    void deepNestingIsRefusedInsteadOfOverflowingTheStack() {
        assertThrows(IllegalArgumentException.class, () -> Json.parse("[".repeat(10_000) + "]".repeat(10_000)));
    }

    @Test
    void quotedTextReadsBackTheSame() {
        String text = "line\n\t\"quoted\" \\ back \u0002 é";
        assertEquals(text, Json.parse(Json.quote(text)));
    }
}
