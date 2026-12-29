package com.pilzbros.archiver.modules;

import com.pilzbros.archiver.ArchiverAddon;
import com.pilzbros.archiver.survey.SurveyLocation;
import com.pilzbros.archiver.survey.SurveyRunner;
import com.pilzbros.archiver.survey.WarpSurvey;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo;
import net.minecraft.network.protocol.game.ServerboundCommandSuggestionPacket;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.level.border.WorldBorder;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Finds out which worlds a server has and which warp leads to each: gets the list of warps, visits every one of them and
 * writes warps.csv (every warp and where it leads) and worlds.csv (every world and one warp to get there).
 *
 * Progress is saved after every warp. After a disconnect it continues when you're back on the server, as long as the
 * module is still on.
 */
public class WarpSurveyModule extends Module {
    /** Chunks around the player that have to arrive before the ground counts as loaded. */
    private static final int GROUND_RADIUS = 2;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgCommands = settings.createGroup("Commands");

    private final Setting<Integer> limitSetting = sgGeneral.add(new IntSetting.Builder()
        .name("Stop After")
        .description("Stop after this many warps, to check the files before doing the rest. Enable the module again to continue. 0 does all of them.")
        .defaultValue(5)
        .min(0)
        .sliderMax(50)
        .build()
    );

    private final Setting<Double> staySetting = sgGeneral.add(new DoubleSetting.Builder()
        .name("Stay (Seconds)")
        .description("How long to stay at a warp after the ground has loaded. With the world downloader running, this is also what gives it time to save the area.")
        .defaultValue(6)
        .min(1)
        .sliderMax(30)
        .build()
    );

    private final Setting<Double> pauseSetting = sgGeneral.add(new DoubleSetting.Builder()
        .name("Pause (Seconds)")
        .description("Extra time before the next warp.")
        .defaultValue(3)
        .min(1)
        .sliderMax(30)
        .build()
    );

    private final Setting<Double> timeoutSetting = sgGeneral.add(new DoubleSetting.Builder()
        .name("Timeout (Seconds)")
        .description("How long to wait for a warp to work before trying again. A warp is tried three times.")
        .defaultValue(15)
        .min(3)
        .sliderMax(60)
        .build()
    );

    private final Setting<Boolean> hoverSetting = sgGeneral.add(new BoolSetting.Builder()
        .name("Hover")
        .description("Start flying on arrival if the server allows it (creative, spectator or /fly), so you don't fall. Never flies without permission.")
        .defaultValue(true)
        .build()
    );

    private final Setting<String> nameSetting = sgGeneral.add(new StringSetting.Builder()
        .name("Survey Name")
        .description("Folder to save this survey in. Leave empty to use the server address. Useful with the world downloader, as its address is localhost for every server.")
        .defaultValue("")
        .build()
    );

    private final Setting<String> warpCommandSetting = sgCommands.add(new StringSetting.Builder()
        .name("Warp Command")
        .description("Command to go to a warp, without the slash.")
        .defaultValue("warp")
        .build()
    );

    private final Setting<String> listCommandSetting = sgCommands.add(new StringSetting.Builder()
        .name("List Command")
        .description("Command that lists the warps, without the slash. The list comes from tab-completing the warp command, this one is used to check that none are missing.")
        .defaultValue("warps")
        .build()
    );

    private final Setting<String> arrivalCommandSetting = sgCommands.add(new StringSetting.Builder()
        .name("Arrival Command")
        .description("Command to run after each warp if you're not in creative or spectator there, e.g. 'gamemode creative', without the slash. Some servers put you back in survival when you change worlds, where mobs can kill you.")
        .defaultValue("")
        .build()
    );

    private SurveyRunner runner;

    // Hashed seed of the current world, from the packet that put the player there. Also kept while the module is off, as
    // it's only sent on entering a world.
    private volatile Long hashedSeed;

    public WarpSurveyModule() {
        super(ArchiverAddon.CATEGORY, "warp-survey", "Visits every warp on the server to find out which worlds it has and how to get there.");
        MeteorClient.EVENT_BUS.subscribe(new SeedListener());
    }

    @Override
    public WWidget getWidget(GuiTheme theme) {
        WButton button = theme.button("Start Over");
        button.tooltip = "Forget the warps visited so far. The existing files are moved to a folder starting with old-.";
        button.action = this::startOver;
        return button;
    }

    @Override
    public String getInfoString() {
        return runner == null ? null : runner.getStatus();
    }

    @Override
    public void onActivate() {
        runner = null;
        if (mc.player == null || mc.getConnection() == null) return;

        WarpSurvey survey = openSurvey();
        if (survey == null) {
            toggle();
            return;
        }
        // the server lists the worlds it has when you join
        survey.addListedWorlds(mc.getConnection().levels().stream().map(el -> el.identifier().toString()).sorted().toList());

        runner = new SurveyRunner(new GameClient(), survey, new SurveyRunner.Options(
            command(warpCommandSetting), command(listCommandSetting), command(arrivalCommandSetting),
            staySetting.get(), pauseSetting.get(), timeoutSetting.get(), limitSetting.get()
        ));
        info("Getting the list of warps. Files are saved in %s", survey.getFolder());
    }

    @Override
    public void onDeactivate() {
        runner = null;
    }

    private static String command(Setting<String> setting) {
        return setting.get().strip().replaceFirst("^/", "");
    }

    /**
     * The survey of the current server, null if its files can't be read.
     */
    public WarpSurvey openSurvey() {
        ServerData server = mc.getCurrentServer();
        String address = server == null ? "singleplayer" : server.ip;
        String name = nameSetting.get().isBlank() ? address : nameSetting.get().strip();
        // keeps the name from pointing to another folder
        String folder = name.replaceAll("[^A-Za-z0-9_.-]", "_").replaceAll("^\\.+", "_");
        try {
            return WarpSurvey.load(MeteorClient.FOLDER.toPath().resolve(Path.of("warp-survey", folder)), address);
        } catch (IOException ex) {
            error("%s", ex.getMessage());
            return null;
        }
    }

    public void startOver() {
        if (isActive()) toggle();
        WarpSurvey survey = openSurvey();
        if (survey == null) return;
        try {
            survey.startOver();
            info("Enable the module to survey all warps again.");
        } catch (IOException ex) {
            error("Can't move the old files: %s", ex.getMessage());
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (runner == null || mc.player == null || mc.level == null) return;

        if (mc.player.isDeadOrDying()) {
            warning("You died, stopping the survey. Enable the module again to continue.");
            toggle();
            return;
        }

        if (hoverSetting.get()) hover(mc.player);
        runner.tick(System.currentTimeMillis());
        if (runner.isDone()) toggle();
    }

    private static void hover(LocalPlayer player) {
        Abilities abilities = player.getAbilities();
        if (abilities.mayfly && !abilities.flying) {
            abilities.flying = true;
            player.onUpdateAbilities();
        }
    }

    @EventHandler
    private void onReceiveMessage(ReceiveMessageEvent event) {
        String message = event.getMessage().getString();
        // our own messages come through here as well
        if (runner != null && !message.startsWith("[Meteor]")) runner.onMessage(message);
    }

    /** Packets arrive on another thread, the runner isn't made for that. */
    @EventHandler
    private void onReceivePacket(PacketEvent.Receive event) {
        if (event.packet instanceof ClientboundCommandSuggestionsPacket packet) {
            List<String> names = packet.suggestions().stream().map(ClientboundCommandSuggestionsPacket.Entry::text).toList();
            mc.execute(() -> {
                if (runner != null) runner.onCompletions(packet.id(), names);
            });
        } else if (event.packet instanceof ClientboundPlayerPositionPacket || event.packet instanceof ClientboundRespawnPacket) {
            mc.execute(() -> {
                if (runner != null) runner.onTeleport();
            });
        }
    }

    private class SeedListener {
        @EventHandler
        private void onReceivePacket(PacketEvent.Receive event) {
            if (event.packet instanceof ClientboundLoginPacket packet) {
                hashedSeed = seed(packet.commonPlayerSpawnInfo());
            } else if (event.packet instanceof ClientboundRespawnPacket packet) {
                hashedSeed = seed(packet.commonPlayerSpawnInfo());
            }
        }

        private Long seed(CommonPlayerSpawnInfo info) {
            return info == null ? null : info.seed();
        }
    }

    private class GameClient implements SurveyRunner.Client {
        @Override
        public void runCommand(String command) {
            if (mc.getConnection() != null) mc.getConnection().sendCommand(command);
        }

        @Override
        public void requestCompletions(int id, String text) {
            if (mc.getConnection() != null) mc.getConnection().send(new ServerboundCommandSuggestionPacket(id, text));
        }

        @Override
        public SurveyLocation location() {
            if (mc.player == null || mc.level == null) return null;

            WorldBorder border = mc.level.getWorldBorder();
            String type = mc.level.dimensionTypeRegistration().unwrapKey().map(el -> el.identifier().toString()).orElse("");
            String gameMode = mc.gameMode == null ? "" : mc.gameMode.getPlayerMode().getName().toLowerCase(Locale.ROOT);
            return new SurveyLocation(mc.level.dimension().identifier().toString(), hashedSeed, type,
                mc.player.getX(), mc.player.getY(), mc.player.getZ(), mc.player.getYRot(), mc.player.getXRot(),
                border.getCenterX(), border.getCenterZ(), border.getSize(), gameMode);
        }

        @Override
        public boolean isGroundLoaded() {
            if (mc.player == null || mc.level == null) return false;
            int chunkX = mc.player.getBlockX() >> 4;
            int chunkZ = mc.player.getBlockZ() >> 4;
            for (int x = -GROUND_RADIUS; x <= GROUND_RADIUS; x++) {
                for (int z = -GROUND_RADIUS; z <= GROUND_RADIUS; z++) {
                    if (!mc.level.getChunkSource().hasChunk(chunkX + x, chunkZ + z)) return false;
                }
            }
            return true;
        }

        @Override
        public void info(String message) {
            WarpSurveyModule.this.info("%s", message);
        }

        @Override
        public void warning(String message) {
            WarpSurveyModule.this.warning("%s", message);
        }
    }
}
