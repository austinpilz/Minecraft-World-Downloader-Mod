package com.pilzbros.archiver.commands;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.pilzbros.archiver.modules.WarpSurveyModule;
import com.pilzbros.archiver.survey.WarpSurvey;
import meteordevelopment.meteorclient.commands.Command;
import net.minecraft.client.multiplayer.ClientSuggestionProvider;

import java.io.IOException;

public class WarpSurveyCommand extends Command {
    private final WarpSurveyModule module;

    public WarpSurveyCommand(WarpSurveyModule module) {
        super("warp-survey", "Shows and changes the results of the Warp Survey module.");
        this.module = module;
    }

    @Override
    public void build(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {
        builder.then(literal("worlds").executes(context -> {
            WarpSurvey survey = module.openSurvey();
            if (survey == null) return SINGLE_SUCCESS;

            for (WarpSurvey.World world : survey.getWorlds()) {
                info("(highlight)%s(default): %s", world.name(), world.warp() == null
                    ? "no warp" : world.warp().warp + " (" + world.warps().size() + " warps)");
            }
            info("%d of %d warps visited, %d failed. Files are in %s",
                survey.getResults().size(), survey.getWarps().size(), survey.getFailed().size(), survey.getFolder());
            return SINGLE_SUCCESS;
        }));

        // both change the files, which the running survey would write over
        builder.then(literal("use").then(argument("warp", StringArgumentType.greedyString()).executes(context -> {
            WarpSurvey survey = openForChange();
            if (survey == null) return SINGLE_SUCCESS;

            String warp = StringArgumentType.getString(context, "warp");
            String world = survey.choose(warp);
            if (world == null) error("Warp %s hasn't been visited.", warp);
            else if (save(survey)) info("Using warp %s for %s.", warp, world);
            return SINGLE_SUCCESS;
        })));

        builder.then(literal("retry-failed").executes(context -> {
            WarpSurvey survey = openForChange();
            if (survey == null) return SINGLE_SUCCESS;

            int failed = survey.retryFailed();
            if (save(survey)) info("%d warps will be tried again. Enable the module to start.", failed);
            return SINGLE_SUCCESS;
        }));
    }

    private WarpSurvey openForChange() {
        if (module.isActive()) {
            error("Turn the Warp Survey module off first.");
            return null;
        }
        return module.openSurvey();
    }

    private boolean save(WarpSurvey survey) {
        try {
            survey.save();
            return true;
        } catch (IOException ex) {
            error("Can't save the survey: %s", ex.getMessage());
            return false;
        }
    }
}
