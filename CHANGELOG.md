# Changelog

## 3.0.1

### New

- Added a **Tier Format** setting (`HT1 / LT5` or `S / F` letter grades, such as `HT3` as `B-`) in Settings on Fabric, Forge 1.8.9, Ornithe 1.8.9, and OneConfig.

## 3.0.0

A redesign of every screen and a much faster player search. Your settings carry over automatically.

### New

- **New look.** Settings, player search and the lookup popup now look like Minecraft's own screens, with vanilla buttons and text boxes that follow your resource pack.
- **Instant player search.** Results start loading while you type, so they are usually there the moment you press Enter, and every tier list appears at once instead of one by one.
- **Faster everywhere.** Lookups reuse open connections (HTTP/2 on Fabric), tiers are cached on disk between sessions, and repeat lookups are instant.
- **Tier Tests first.** Tier Tests and Tier Tests Legacy are listed before the other tier lists.
- The lookup popup uses the same tier colors as nametags, and shows each list's logo, including MCPVP's.
- Recently searched players can be opened again with one click.
- New mod icon.

### Fixed

- The Discord button now opens tiertests.com/discord.
- Opening player search right after starting the game could load each tier list's gamemodes twice before showing anything.
- Searches no longer fail for a while after Mojang's name lookup is rate limited.

## 2.0.0

A rewrite of the whole mod. Your settings carry over automatically.

### New

- **MCPVP** tier list, including its middle tiers (HT, MT, LT).
- **Tier Tests Legacy** list on every version, and modern lists on Forge 1.8.9.
- Support for **Minecraft 26.3**.
- **Ornithe** support: Tier Tagger now runs on Fabric for Minecraft 1.8.9 through [Ornithe](https://ornithemc.net), and works in [OneClient](https://polyfrost.org/projects/oneclient) alongside its nametag and performance mods.
- Gamemode icons on 1.8.9, in nametags, the tab list, the lookup popup and player search.
- Real icons for the Tier Tests legacy gamemodes (Bedfight, Bedwars, Boxing, Bridge, Build UHC, Emerald Rush, Fireball Fight, No Debuff and Sumo) on every version.
- Forge 1.8.9 now has the same features as Fabric: two tags, every display mode, the lookup popup, player search and all tier lists. It uses Forge's own events, so it works with other 1.8.9 mods and clients.
- Simpler settings in the style of Minecraft's own option screens, with tooltips. The gamemode button now also offers your best tier or overall rank, and the second tag is a single button.
- Player search now looks like Minecraft's own list screens.
- `/tiertagger` opens the settings and `/tiertagger <name>` searches a player, on every version.
- Settings in **Mod Menu** (Fabric), Forge's mod list and the **OneConfig** menu (OneClient).
- New default keys that do not clash with OneClient's mods: **I** opens the settings, **U** looks up the nearest player and **Z** the last player you hit.
- **Retired** tiers are marked with an R, and peak tiers are shown for every list that reports them.
- Option to hide the Tier Tests badge.

### Fixed

- MCTiers stopped working after it moved to mctiers.net.
- The secondary tag often ignored its selected gamemode when the primary list had a gamemode with the same name.
- Lists other than the primary one could lose tiers whose gamemode was missing from the primary list.
- Minecraft 1.21 and 1.21.1 crashed when loading entity renderers.
- Switching tier lists while tiers were loading could drop a player's tiers for two minutes.
- Tags flickered off every five minutes while they were refreshed.
- The Discord button always opened the fallback invite instead of the configured one.
- The update check made a broken request first on every launch.
- MCPVP search results could match the wrong player.
- "Best tier" mode could show the selected gamemode instead of the best one.
- Gamemodes without an icon showed broken symbols on 1.8.9.
- Dark gamemode colors, like No Debuff's, were hard to read in the popup and player search.
- The nametag in the settings preview floated away from the player.

### Faster

- Players are only fetched when they are drawn, instead of scanning the whole world every two seconds.
- Peak tiers are only fetched for lookups and are cached, instead of one request per gamemode for every player.
- Cached tiers are shown while they refresh, failed requests back off, and requests are spread out so busy servers no longer hit API rate limits.
- Smaller download: the YAML library is gone and settings are stored as JSON.
