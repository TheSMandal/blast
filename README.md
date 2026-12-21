# Blast

Providers for Zayn Play / CloudStream.

## Add it to the app

Add this URL as a repository in Zayn Play (Settings -> Providers -> Add Repository):

```
https://raw.githubusercontent.com/TheSMandal/blast/main/repo.json
```

## Build

Pushing to `main` runs GitHub Actions, which builds the plugins with
`./gradlew make makePluginsJson` and publishes the `.cs3` files plus
`plugins.json` to the `builds` branch.
