# OTT BLAST

One CloudStream / Zayn Play provider with all OTT sections inside:

- Trending
- Latest Release (Movies and Series)
- Netflix (Movies and Series)
- Prime Video (Movies and Series)
- JioHotstar (Movies and Series)
- SonyLIV (Movies and Series)
- Crunchyroll (Series and Movies)
- MX Player (Movies and Series)
- Kids (Movies and Series)

Includes search, title details with cast and recommendations, seasons and
episodes, multi-quality streams and subtitles where the source provides them.

## Add it to the app

Add this URL as a repository in Zayn Play (Settings -> Providers -> Add Repository):

```
https://raw.githubusercontent.com/TheSMandal/ott-blast/main/repo.json
```

## Build

Pushing to `main` runs GitHub Actions, which builds the plugin with
`./gradlew make makePluginsJson` and publishes the `.cs3` plus `plugins.json`
to the `builds` branch.

## What's new

- v5: Back to one single OTT BLAST provider with all sections inside,
  replacing the 9 separate providers. Playback is unchanged from v4:
  Moonflix server first, PlayAPI CastleTV via the worker endpoint only,
  primary signed-proxy streams, direct streams last.
- v4: Playback round 4. Reverted the PlayAPI CastleTV server to the
  previous worker endpoint only. The main endpoint added in v3 could hang
  for a long time while loading servers, which coincided with Moonflix
  playback stopping; Moonflix is again independent of that stage.
- v3: Playback round 3. The PlayAPI CastleTV server loaded from the main
  PlayAPI endpoint first, with the previous endpoint as fallback.
