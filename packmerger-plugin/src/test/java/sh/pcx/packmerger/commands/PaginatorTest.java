package sh.pcx.packmerger.commands;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PaginatorTest {

    private static List<String> lines(int n) {
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) out.add("line " + i);
        return out;
    }

    @Test
    void pagesAndClamping() {
        assertEquals(1, Paginator.pages(0));
        assertEquals(1, Paginator.pages(10));
        assertEquals(2, Paginator.pages(11));
        assertEquals(1, Paginator.clamp(0, 25));
        assertEquals(3, Paginator.clamp(99, 25));
    }

    @Test
    void pageContents() {
        List<String> l = lines(25);
        assertEquals(lines(10), Paginator.page(l, 1));
        assertEquals(List.of("line 21", "line 22", "line 23", "line 24", "line 25"), Paginator.page(l, 3));
        assertEquals(Paginator.page(l, 3), Paginator.page(l, 7));
        assertTrue(Paginator.page(List.of(), 1).isEmpty());
    }
}
