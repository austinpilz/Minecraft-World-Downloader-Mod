# Warp Survey
Some servers have dozens of worlds and hundreds of warps, with nothing to tell you which warp leads where. The Warp
Survey module visits every warp once and writes down where it ended up, so you know which worlds there are and have one
warp to get to each of them.

## Running it
1. To save the area around every warp as well, start the [world downloader](https://github.com/austinpilz/minecraft-world-downloader) with a new output folder and connect through it.
2. Join the server and check that `/warp` works for you. If the server lets you use creative or spectator, set **Arrival Command** to `gamemode creative`. Many servers put you back in survival when you change worlds.
3. If you connect through the world downloader, set **Survey Name** to the server's name. The address is `localhost` for every server otherwise.
4. Turn on **Warp Survey** in the Archiver category. The first time it stops after 5 warps. Check the files, set **Stop After** to 0 and turn it on again.

It takes 10 to 15 seconds per warp. Progress is saved after every warp. If you're disconnected, it continues when you're back on the server.

## Files
In `.minecraft/meteor-client/warp-survey/<server>/`:

- `worlds.csv`: every world and the warp to use for it. That's the world's spawn warp if there is one, otherwise the warp nearest to 0,0. Worlds that no warp leads to are listed without one.
- `warps.csv`: every warp, where it leads, the world border there, and what the server said if it didn't work.
- `survey.json`: the progress. Don't edit this one.

`hashed_seed` is the same as `hashedSeed` in the world downloader's `worlds.json`.

## Commands
| Command | What it does |
|---|---|
| `.warp-survey worlds` | List the worlds found so far |
| `.warp-survey use <warp>` | Use this warp for the world it leads to |
| `.warp-survey retry-failed` | Try the failed warps again the next time you turn the module on |

The **Start Over** button in the module's settings forgets the results. The old files are moved to a folder starting with `old-`.

## Good to know
- The list of warps comes from tab-completing `/warp `. It's checked against the number shown by `/warps`, and if they differ all pages of `/warps` are read. This is made for EssentialsX. For other plugins, change the commands in the settings.
- A warp is tried three times. Being on a cooldown doesn't count as a try.
- The module only flies if the server allows it, and never moves by itself.
