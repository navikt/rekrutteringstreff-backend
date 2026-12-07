# Dependabot og automerge i repoene til team Toi

**Status:** Innført. Dependabot og automerge er satt opp i kandidatsok-api, kandidat-api, rekrutteringstreff-backend og toi-rapids-and-rivers. Notatet beskriver oppsettet og det som gjenstår.

## Slik er det nå

| Repo | Automerge | Deploy etter automerge |
| --- | --- | --- |
| rekrutteringsbistand-kandidatsok-api | Felles `dependabot-automerge-gradle.yaml@v20` | `deploy.yaml` |
| rekrutteringsbistand-kandidat-api | Egen kopi i repoet | `deploy.yml` |
| rekrutteringstreff-backend | Felles `dependabot-automerge-gradle.yaml@v20` | Alle 3 appene |
| toi-rapids-and-rivers | Felles `dependabot-automerge-gradle.yaml@v20` | Alle 22 appene |

Alle repoene kjører Dependabot daglig. `dependabot.yml` må ligge i hvert repo, fordi GitHub bare leser den fra repoet selv. Malen ligger i `maler/dependabot-gradle.yml` i [`toi-github-actions-workflows`](https://github.com/navikt/toi-github-actions-workflows).

Automerge bygger PR-en med `./gradlew build`. Er alle oppdateringene patch eller minor, squash-merger den og starter deploy-workflowene med `gh workflow run`. Det må den gjøre selv, fordi en merge med `GITHUB_TOKEN` ikke utløser `on: push`. Major-oppdateringer merger vi manuelt.

`rapids-and-rivers` har versjoner som `2026111908531795074794`. Dependabot leser hele tallet som major-versjon, så de PR-ene blir aldri automerget.

## Monorepoene

### dependabot.yml

Begge monorepoene er ett Gradle-bygg med `apps:*` og `technical-libs:*` i `settings.gradle.kts`. Med `directory: "/"` finner Dependabot alle underprosjektene, `buildSrc/build.gradle.kts` og `gradle/libs.versions.toml`.

Dependabot kan bare nå hoster som er deklarert under `registries` i `dependabot.yml`, også når registeret er åpent. Det holder ikke at registeret står i byggefilene. Uten `nav-speil` finner Dependabot ikke `rapids-and-rivers`. I toi-rapids-and-rivers trengs også `confluent` for `io.confluent:kafka-avro-serializer`.

```yaml
version: 2
registries:
  nav-speil:
    type: maven-repository
    url: https://github-package-registry-mirror.gc.nav.no/cached/maven-release
updates:
  - package-ecosystem: gradle
    directory: "/"
    registries:
      - nav-speil
    schedule:
      interval: daily
    groups:
      minor-og-patch:
        patterns: ["*"]
        update-types: [minor, patch]
      major:
        patterns: ["*"]
        update-types: [major]
  - package-ecosystem: github-actions
    directory: "/"
    schedule:
      interval: daily
```

Se `.github/dependabot.yml` i repoene for hele oppsettet, med tidspunkt, cooldown, labels og `ignore`.

### Versjonene i buildSrc

Dependabot leser ikke convention-pluginene i `buildSrc/src/main/kotlin/*.gradle.kts`. Versjonene der ligger derfor i `gradle/libs.versions.toml`, og pluginene leser katalogen med `the<VersionCatalogsExtension>().named("libs")`. Dependabot lager PR-er for katalogen, for eksempel #283 og #284 i rekrutteringstreff-backend.

Dependabot oppdaterer bare versjoner som minst én oppføring under `[libraries]` bruker.

### rapids-and-rivers hentes fra Nav-speilet

Rotmodulen publiseres som `com.github.navikt:rapids-and-rivers`, og undermodulene som `com.github.navikt.rapids-and-rivers:<modul>`. Begge finnes på Nav-speilet.

Tidligere sto JitPack først i `repositories`, så Gradle hentet modulene derfra. JitPack bygger sine egne jar-filer fra GitHub-repoet. Nå er JitPack fjernet fra begge monorepoene.

### Deploy etter merge

Automerge starter alle deploy-workflowene etter hver merge. En endring i `buildSrc`, `gradle/libs.versions.toml` eller et felles bibliotek kan treffe alle appene. Vi deployer heller én gang for mye enn å la en app stå på gamle versjoner.

Vi vurderte to andre alternativer:

- Automerge leser `on.push.paths` i hver deploy-workflow og starter bare de som en push med endringene ville startet. Det fungerte, men vi droppet det foreløpig for å holde den felles workflowen enkel.
- En GitHub App merger, slik at mergen utløser `on: push` og path-filtrene avgjør hva som deployes. Det krever en GitHub App og en secret i repoet.

Path-filtrene i deploy-workflowene gjelder fortsatt for vanlige push. De må dekke alt appen er avhengig av, for eksempel `buildSrc/**`, `gradle/libs.versions.toml`, `gradle/wrapper/gradle-wrapper.properties` og de felles bibliotekene appen bruker.

### Byggetid og tester

Automerge kjører `./gradlew build` for hele repoet. I toi-rapids-and-rivers bygger og tester det alle 22 appene i samme jobb, med en grense på 30 minutter. Gradle kjører testene i flere apper samtidig. Tester må derfor bruke ledige porter, for eksempel `options().dynamicPort()` i WireMock, og ikke faste porter som en annen app også bruker.

## Ulike versjoner av samme bibliotek

I rekrutteringstreff-backend har appene nå like versjoner av Javalin (7.3.0), HikariCP (7.1.0) og Micrometer (1.18.0). PostgreSQL JDBC er 42.7.15 i aktivitetskort og rekrutteringstreff-api, men 42.7.5 i rekrutteringstreff-minside-api.

Dependabot oppdaterer hver `build.gradle.kts` for seg, så slike forskjeller blir værende til vi flytter versjonen til `libs.versions.toml`.

## Det som gjenstår

1. Vurdere `weekly` i stedet for `daily` i monorepoene. Når alt deployes etter hver merge, gir daglige oppdateringer daglige prod-deployer av alle Kafka-konsumentene.
2. Bytte kandidat-api til den felles automerge-workflowen.
3. Oppdatere PostgreSQL JDBC i rekrutteringstreff-minside-api, eller flytte versjonen til `libs.versions.toml`.
