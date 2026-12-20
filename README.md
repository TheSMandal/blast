# OTT BLAST

CloudStream / Zayn Play provider with separate OTT sections:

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
`./gradlew make makePluginsJson` and publishes `OTTBlast.cs3` plus
`plugins.json` to the `builds` branch.

## What's new

- v3: Playback fix. Primary streams now use the same signed proxy route as
  the source site's own player, and the Moonflix HLS server is included as
  an additional playback route.
- v1: First release with all OTT sections, search, details, episodes,
  multi-quality streams and subtitles.
