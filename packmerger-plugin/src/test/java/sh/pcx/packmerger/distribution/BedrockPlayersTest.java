package sh.pcx.packmerger.distribution;

import org.geysermc.geyser.api.GeyserApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BedrockPlayersTest {

    private static final UUID JAVA = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID FLOODGATE = new UUID(0L, 2535428543721L);

    @AfterEach
    void clear() {
        GeyserApi.BEDROCK.clear();
    }

    @Test
    void eitherSourceSayingYes_isABedrockPlayer() {
        BedrockPlayers.Source yes = id -> true;
        BedrockPlayers.Source no = id -> false;
        BedrockPlayers.Source absent = id -> null;
        assertTrue(new BedrockPlayers(yes, absent).isBedrock(JAVA));
        assertTrue(new BedrockPlayers(absent, yes).isBedrock(JAVA));
        assertTrue(new BedrockPlayers(no, yes).isBedrock(JAVA));
        assertFalse(new BedrockPlayers(no, absent).isBedrock(JAVA));
        assertFalse(new BedrockPlayers(absent, absent).isBedrock(FLOODGATE), "nothing installed: nobody is Bedrock");
    }

    @Test
    void geyserApi_isCalledReflectively() {
        BedrockPlayers.Geyser geyser = new BedrockPlayers.Geyser(() -> getClass().getClassLoader());
        // A Geyser player with a linked Java account has an ordinary Java UUID.
        GeyserApi.BEDROCK.add(JAVA);
        assertEquals(Boolean.TRUE, geyser.isBedrock(JAVA));
        assertEquals(Boolean.FALSE, geyser.isBedrock(UUID.randomUUID()));
        assertNull(new BedrockPlayers.Geyser(() -> null).isBedrock(JAVA), "Geyser not installed");
    }

    @Test
    void floodgateInstalledButApiMissing_fallsBackToTheUuidScheme() {
        // The test class loader has no FloodgateApi class, as with a broken Floodgate install.
        BedrockPlayers.Floodgate floodgate = new BedrockPlayers.Floodgate(() -> getClass().getClassLoader());
        assertEquals(Boolean.TRUE, floodgate.isBedrock(FLOODGATE));
        assertEquals(Boolean.FALSE, floodgate.isBedrock(JAVA));
        // Geyser has no such fallback: no API, no answer.
        assertNull(new BedrockPlayers.Geyser(() -> new ClassLoader(null) {}).isBedrock(FLOODGATE));
    }
}
