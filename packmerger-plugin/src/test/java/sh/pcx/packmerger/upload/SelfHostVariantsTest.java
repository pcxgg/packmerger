package sh.pcx.packmerger.upload;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SelfHostVariantsTest {

    private static PackHttpHandler.ServedPack pack(String sha) {
        return new PackHttpHandler.ServedPack(new File("/snap/" + sha + ".zip"), sha);
    }

    @Test
    void variantsAreFoundBySha1() {
        SelfHostVariants v = new SelfHostVariants();
        v.add("main1", pack("v1"));
        assertEquals(pack("v1"), v.find("v1"));
        assertNull(v.find("nope"));
        assertNull(v.find(null));
        assertTrue(v.holds(new File("/snap/v1.zip")));
        assertFalse(v.holds(new File("/snap/main1.zip")));
    }

    @Test
    void groupsOfTheCurrentAndPreviousPackAreKept() {
        SelfHostVariants v = new SelfHostVariants();
        v.add("main1", pack("v1"));
        v.add("main2", pack("v2"));
        v.add("main3", pack("v3"));
        v.retainGroups(Set.of("main3", "main2"));
        assertNull(v.find("v1"), "the group of an older pack is dropped");
        assertFalse(v.holds(new File("/snap/v1.zip")), "so its snapshot may be deleted");
        assertNotNull(v.find("v2"));
        assertNotNull(v.find("v3"));
    }

    @Test
    void variantsUploadedBeforeAnyPackAreGrouped() {
        SelfHostVariants v = new SelfHostVariants();
        v.add(null, pack("v1"));
        assertNotNull(v.find("v1"));
    }

    @Test
    void queryParsing() {
        assertEquals("abc", SelfHostVariants.variantParam("variant=abc"));
        assertEquals("abc", SelfHostVariants.variantParam("pm-verify=x&variant=abc"));
        assertNull(SelfHostVariants.variantParam("pm-verify=x"));
        assertNull(SelfHostVariants.variantParam(null));
    }

    @Test
    void variantUrls() {
        assertEquals("http://h:1/pack?variant=ab", SelfHostVariants.withVariant("http://h:1/pack", "ab"));
        assertEquals("https://h/p.zip?k=1&variant=ab", SelfHostVariants.withVariant("https://h/p.zip?k=1", "ab"));
        assertEquals("https://h/p?variant=ab#f", SelfHostVariants.withVariant("https://h/p#f", "ab"));
    }
}
