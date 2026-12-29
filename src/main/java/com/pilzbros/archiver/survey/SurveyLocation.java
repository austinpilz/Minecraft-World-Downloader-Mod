package com.pilzbros.archiver.survey;

/**
 * Where the player is, and what the client knows about the world they are in.
 *
 * @param world         name the server gives the world, e.g. {@code minecraft:survival_nether}
 * @param hashedSeed    hashed seed the server sent on entering the world, or null if it hasn't been seen
 * @param dimensionType e.g. {@code minecraft:the_nether}
 */
public record SurveyLocation(
    String world, Long hashedSeed, String dimensionType,
    double x, double y, double z, float yaw, float pitch,
    double borderCenterX, double borderCenterZ, double borderSize,
    String gameMode
) {
}
