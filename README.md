# OTT BLAST

CloudStream / Zayn Play providers, one per OTT section:

- Trending
- Latest Release (Movies and Series)
- Netflix (Movies and Series)
- Prime Video (Movies and Series)
- JioHotstar (Movies and Series)
- SonyLIV (Movies and Series)
- Crunchyroll (Series and Movies)
- MX Player (Movies and Series)
- Kids (Movies and Series)

Each provider includes search, title details with cast and recommendations,
seasons and episodes, multi-quality streams and subtitles where the source
provides them.

## Add it to the app

Add this URL as a repository in Zayn Play (Settings -> Providers -> Add Repository):

```
https://raw.githubusercontent.com/TheSMandal/ott-blast/main/repo.json
```

## Build

Pushing to `main` runs GitHub Actions, which builds the plugins with
`./gradlew make makePluginsJson` and publishes one `.cs3` per provider plus
`plugins.json` to the `builds` branch.

## What's new

- v4 (all providers): Playback round 4. Reverted the PlayAPI CastleTV
  server to the previous worker endpoint only. The main endpoint added in
  v3 could hang for a long time while loading servers, which coincided
  with Moonflix playback stopping; Moonflix is again independent of that
  stage. No section or rail changes.
- v3 (all providers): Playback round 3. The PlayAPI CastleTV server now
  loads from the main PlayAPI endpoint first (the previous endpoint often
  omitted CastleTV entirely and returned nothing for series), with the
  previous endpoint kept as fallback, so the CastleTV server appears
  reliably for both movies and series.
- v2 (all providers): Playback round 2. Added the PlayAPI CastleTV HLS
  server (proven playlist and segment bytes) after Moonflix, and primary
  and direct stream links now send browser-style origin-only referer
  headers instead of the full watch-page URL.
- Split release: each OTT section is now its own provider (Trending, Latest
  Release, Netflix, Prime Video, JioHotstar, SonyLIV, Crunchyroll, MX Player
  and Kids), with the playback fix included.
- v3: Playback fix. Primary streams now use the same signed proxy route as
  the source site's own player, and the Moonflix HLS server is included as
  an additional playback route.
- v1: First release with all OTT sections, search, details, episodes,
  multi-quality streams and subtitles.
