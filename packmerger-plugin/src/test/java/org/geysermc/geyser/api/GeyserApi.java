package org.geysermc.geyser.api;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Test stand-in for Geyser's API entry point, with the two members
 * {@code BedrockPlayers} calls reflectively ({@code api()} and {@code isBedrockPlayer}).
 */
public final class GeyserApi {
    public static final Set<UUID> BEDROCK = new HashSet<>();
    private static final GeyserApi INSTANCE = new GeyserApi();

    public static GeyserApi api() {
        return INSTANCE;
    }

    public boolean isBedrockPlayer(UUID uuid) {
        return BEDROCK.contains(uuid);
    }
}
