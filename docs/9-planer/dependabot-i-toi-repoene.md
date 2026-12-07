# Dependabot og automerge i repoene til team Toi

**Status:** Notat, ikke påbegynt. Arbeidet er uavhengig av [refaktoreringen av kandidat-api](https://github.com/navikt/rekrutteringsbistand-kandidat-api/blob/main/doc/planer/refaktorering/README.md) og kan gjøres når som helst.

## Kort fortalt

- kandidatsok-api har oppsettet, og kandidat-api får en kopi av det i steg 2d: `.github/dependabot.yml` og `.github/workflows/dependabot-automerge.yaml`.
- Når flere repoer har kopien, kan automerge flyttes til en gjenbrukbar workflow i [`toi-github-actions-workflows`](https://github.com/navikt/toi-github-actions-workflows). `dependabot.yml` må fortsatt ligge i hvert repo.
- Monorepoene `toi-rapids-and-rivers` og `rekrutteringstreff-backend` kan også få én `dependabot.yml` og én automerge-workflow hver. Det som er annerledes der, er deployen etter merge, versjonene i `buildSrc` og at appene har ulike versjoner av samme bibliotek.

## Slik er det i dag

| Repo | Dependabot | Automerge | Deploy |
| --- | --- | --- | --- |
| rekrutteringsbistand-kandidatsok-api | Ja | Ja | `deploy.yaml` med `build-and-deploy.yaml@v17` |
| rekrutteringsbistand-kandidat-api | Kommer i steg 2d, kopi fra kandidatsok-api | Kommer, kopi | `deploy.yml` med `build-and-deploy.yaml@v17` |
| toi-rapids-and-rivers | Nei | Nei | 22 apper med hver sin `deploy-<app>.yaml` og `deploy-toi-template.yaml`, i tillegg til workflows for topics |
| rekrutteringstreff-backend | Nei | Nei | 3 apper med hver sin `deploy-<app>.yaml` og `deploy-template.yaml` |

Automerge i kandidatsok-api bygger PR-en med `./gradlew build`. Er det patch eller minor, squash-merger den og starter deploy-workflowen med `gh workflow run`. Det må den gjøre selv, fordi en merge med `GITHUB_TOKEN` ikke utløser `on: push`.

## Felles automerge i toi-github-actions-workflows

- **Automerge som gjenbrukbar workflow.** Legg `dependabot-automerge.yaml` med `on: workflow_call` i `toi-github-actions-workflows`, med `java-version` og `deploy-workflow-filnavn` som inputs. Appene beholder en liten workflow med `on: pull_request` og de samme `permissions`, og kaller den felles workflowen. Den felles workflowen ser den samme `github.event.pull_request` som appen, så sjekkene av Dependabot-commiten virker som før.
- **`dependabot.yml` må ligge i hvert repo.** GitHub leser den bare fra repoet selv. Vi legger en mal i README-en til `toi-github-actions-workflows` og kopierer den.
- **Byggejobben forblir egen.** `build-java-gradlew.yaml` logger inn i Nais og pusher image. Det trenger ikke en PR fra Dependabot.
- **Innføring.** Lag en ny versjon (v18) av `toi-github-actions-workflows`, bytt kandidatsok-api først og kandidat-api etterpå, og sjekk at neste PR fra Dependabot blir merget og deployet.

Monorepoene trenger mer enn `deploy-workflow-filnavn`, se under. Den felles workflowen kan få egne inputs for dem, for eksempel mappa med apper og hvilke stier som er felles, eller monorepoene kan ha sin egen automerge.

## Monorepoene

### Én dependabot.yml per repo

Begge monorepoene er ett Gradle-bygg med `apps:*` og `technical-libs:*` i `settings.gradle.kts`. Dependabot med `directory: "/"` finner da alle underprosjektene. GitHub Actions legges til som i dag:

```yaml
version: 2
updates:
  - package-ecosystem: gradle
    directory: "/"
    schedule:
      interval: weekly
    groups:
      minor-og-patch:
        update-types: [minor, patch]
  - package-ecosystem: github-actions
    directory: "/"
    schedule:
      interval: weekly
```

Vi foreslår `weekly` i monorepoene. Én PR kan deploye mange apper, og daglige oppdateringer gir daglige prod-deployer av alle Kafka-konsumentene.

### Deploy etter merge

Hver app har sin egen deploy-workflow med `on: push: paths`. Etter en merge med `GITHUB_TOKEN` kjører ingen av dem. Vi har tre alternativer:

1. **Automerge starter de berørte deploy-workflowene.** Endringer bare i `apps/<app>/` gir `deploy-<app>.yaml`. Endringer i `buildSrc/`, `technical-libs/`, `gradle/` eller rotfilene gir alle. Det krever en liste over hvilke stier som hører til hvilken workflow, og den må holdes lik path-filtrene.
2. **En GitHub App merger.** Da utløser mergen `on: push`, og path-filtrene som finnes, bestemmer hva som deployes. Det er det ryddigste, men vi trenger en GitHub App og en secret i repoet.
3. **Ingen automerge.** Dependabot lager PR-ene, og vi merger selv. Da gjelder path-filtrene som vanlig.

I rekrutteringstreff-backend med 3 apper er alternativ 1 enkelt, og det er greit å deploye alle når noe felles endres. I toi-rapids-and-rivers med 22 apper foreslår vi alternativ 3, eller alternativ 2 hvis vi vil ha automerge.

### Versjonene i buildSrc blir ikke oppdatert

Ifølge [dokumentasjonen til GitHub](https://docs.github.com/en/code-security/reference/supply-chain-security/supported-ecosystems-and-repositories) leser Dependabot disse Gradle-filene uten å kjøre Gradle:

- `build.gradle` og `build.gradle.kts`
- `gradle/libs.versions.toml`
- `gradle.lockfile`
- filer tatt inn med `apply from`

Convention-pluginene i `buildSrc/src/main/kotlin/*.gradle.kts` står ikke på lista. Da får vi ikke PR-er for versjonene der, for eksempel:

- `rapids-and-rivers` i `toi.rapids-and-rivers.gradle.kts`
- `slf4j`, Logback, `logstash-logback-encoder`, JUnit og AssertJ i `toi.common.gradle.kts`, og i rekrutteringstreff-backend også Jackson 3, Micrometer og Guava

Løsningen er å flytte versjonene til `gradle/libs.versions.toml` og la `buildSrc` lese katalogen. Det bør vi teste i ett av repoene før vi stoler på det.

### Ulike versjoner av samme bibliotek

Appene i rekrutteringstreff-backend har i dag ulike versjoner av samme bibliotek:

| Bibliotek | rekrutteringsbistand-aktivitetskort | rekrutteringstreff-api |
| --- | --- | --- |
| Javalin | 7.2.3 | 7.2.4 |
| PostgreSQL JDBC | 42.7.13 | 42.7.14 |
| HikariCP | 6.2.1 | 7.1.0 |

Micrometer er 1.16.7 i `buildSrc` og 1.17.1 i aktivitetskort. Versjonen av `rapids-and-rivers` står både i `buildSrc` og i aktivitetskort, med kommentaren «Må være lik versjonen i buildSrc».

Dependabot oppdaterer hver fil for seg, så forskjellene blir værende. Med versjonene i `libs.versions.toml` får hvert bibliotek én versjon, og Dependabot lager én endring for alle appene.

### Byggetid

Automerge kjører `./gradlew build` for hele repoet. I toi-rapids-and-rivers bygger og tester det alle 22 appene for hver PR fra Dependabot.

## Rekkefølge

1. Felles automerge i `toi-github-actions-workflows` for kandidatsok-api og kandidat-api.
2. rekrutteringstreff-backend: `libs.versions.toml`, `dependabot.yml` og automerge som starter de berørte deploy-workflowene.
3. toi-rapids-and-rivers: `libs.versions.toml` og `dependabot.yml` én gang i uka. Automerge bare hvis vi velger GitHub App.

## Åpne spørsmål

1. Krever rulesettene i monorepoene godkjenning før merge, og er squash-merge slått på? Da kan ikke automerge merge uten endringer. Vi har ikke sjekket det.
2. Har teamet eller Nav en GitHub App vi kan bruke til å merge, eller må vi lage en?
3. Leser Dependabot `buildSrc` likevel, for eksempel gjennom `libs.versions.toml`? Test med én bibliotekversjon før vi flytter alt.
