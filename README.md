# agentspaces-grails

Apache Grails 9 plugins making a Grails application a first-class AgentSpaces peer over `agentspaces-spring-boot-starter` and `agentspaces-groovy`.

## Artifacts & Coordinates

All artifacts use group id `ai.badmonkey.agentspaces` and track the AgentSpaces core version (`0.8.0`). Do **not** pin Groovy or Spock versions manually — `org.apache.grails:grails-bom` manages Groovy `6.0.1` (`invokedynamic` on) and Spock `2.5-groovy-6.0`.

| Artifact | Purpose |
|---|---|
| `ai.badmonkey.agentspaces:agentspaces-grails:0.8.0` | Core Grails 9 plugin: `grails-app/agents/*Agent.groovy` artefacts, `SpaceAware` trait injection, compile-time `FleetChecker` AST checks, automatic GORM transactions, `SpaceEventBridge`, `AgentDrain`, `AgentReloader`, `AgentSpacesHealthIndicator`, `AgentSpacesTagLib`, `ShellBindings`, and CLI commands (`agentspaces-work`, `agentspaces-status`, `agentspaces-space`, `agentspaces-run`). |
| `ai.badmonkey.agentspaces:agentspaces-grails-cards:0.8.0` | Grails 9 card authoring plugin: `grails-app/cards/*Card.groovy` artefacts, `GrailsCardDeclarationReader`, `CardRegistry`, `ModelCards`, `AppCards`, `CardClient`, `CardSettings`, and `CardValidation`. |
| `ai.badmonkey.agentspaces:agentspaces-grails-cards-examples:0.8.0` | Reference Grails 9 card plugin (`CsvAssetCard`, `TableProfileCard`) built with JDK and Groovy only. |
| `ai.badmonkey.agentspaces:agentspaces-grails-cli:0.8.0` | Grails 9 generators (`create-agent`, `create-agentspaces-script`, `create-card`, `create-card-plugin`). |
| `ai.badmonkey.agentspaces:agentspaces-grails-testing:0.8.0` | `FleetIntegration` Spock trait for `@Integration` specs with a second in-process peer over loopback TCP, child-JVM satellite launcher, and wall-clock helpers (`writeAndAwait`, `awaitEntry`, `awaitCondition`). |

### Gradle (`build.gradle`)

```groovy
dependencies {
    implementation 'ai.badmonkey.agentspaces:agentspaces-grails:0.8.0'
    implementation 'ai.badmonkey.agentspaces:agentspaces-grails-cards:0.8.0'   // optional: author or call cards
    testImplementation 'ai.badmonkey.agentspaces:agentspaces-grails-testing:0.8.0'
}
```

## Compatibility

| Component | Version |
|---|---|
| Apache Grails | `9.0.0-M1` (targeting `9.0.0` GA; refuses Grails 7 and 8) |
| Spring Boot / Spring Framework | `4.2.0` / `7.1.0` |
| Apache Groovy | `6.0.1` (`invokedynamic` enabled by default) |
| Spock | `2.5-groovy-6.0` |
| Java | Java 21 bytecode (`--release 21`) |
| AgentSpaces Core & Groovy | `0.8.0` (`agentspaces-spring-boot-starter`, `agentspaces-groovy`) |
| Gradle | `9.8.0` |

### Grails `9.0.0-M1` Milestone Notes

1. `org.apache.grails:grails-bom:9.0.0-M1` manages Groovy `6.0.1` and Spock `2.5-groovy-6.0`; omit manual Groovy/Spock version pins.
2. In `9.0.0-M1`, `grails-data-hibernate7` and `DomainClassAutoConfiguration` both register `grailsDomainClassMappingContext`, so Hibernate 7 apps keep Grails' default bean overriding until Grails 9 GA resolves the duplicate. `agentspaces-grails` itself registers every bean via Spring 7 `BeanRegistrar` (`containsBean` guarded) and `@ConditionalOnMissingBean` and passes cleanly with `spring.main.allow-bean-definition-overriding=false`.

## Quick Start

1. Add the Gradle dependencies above to a Grails 9 application.
2. Configure your group and spaces in `grails-app/conf/application.yml`:

```yaml
agentspaces:
  groups:
    - name: orders
      founding: ${ORDERS_FOUNDING:orders-v1}
      seeds: ${ORDERS_SEEDS:}
      spaces:
        - { name: orders }
        - { name: shipments }
        - { name: invoices }
  console:
    enabled: true

grails:
  agentspaces:
    agents:
      enabled: true
    drain-timeout: 10s
    events:
      - { space: shipments, type: orders.records.Shipment, kinds: [WRITTEN, REAPPEARED] }
```

In `development` and `test`, `DevDefaults` automatically supplies `dev-local` and a loopback bind address (an ephemeral free port in `test` so `@Integration` specs never collide). In `production`, `DevDefaults` applies nothing so the starter's `mtls` defaults remain in force.

3. Write an agent artefact under `grails-app/agents/orders/FulfilmentAgent.groovy`:

```groovy
package orders

import ai.badmonkey.agentspaces.agent.annotation.SpaceAgent
import ai.badmonkey.agentspaces.agent.annotation.SpaceTake
import orders.records.Order
import orders.records.Shipment

@SpaceAgent(name = 'fulfilment', description = 'Fulfils paid orders into shipments')
class FulfilmentAgent {
    InvoiceService invoiceService

    @SpaceTake(space = 'orders', lease = '30s', resultSpace = 'shipments')
    Shipment fulfil(Order order) {
        invoiceService.recordFor(order)
        new Shipment(order.orderId(), "SHIP-${order.orderId()}")
    }
}
```

4. Write to a space from any controller, service, tag library, or agent with zero imports via `SpaceAware` and `agentspaces-groovy` operators:

```groovy
space('orders') << new Order('ORD-1', 'CUST-9', 4900L)
```

5. Run `./gradlew check` to verify end-to-end with `FleetIntegration`.

## Annotation Reference

Every core AgentSpaces verb annotation works unchanged in Grails 9 (no Grails-specific verb annotations):

| Annotation | Binds in Grails | GORM Transaction | Compile-Time Check (`FleetChecker`) |
|---|---|---|---|
| `@SpaceTake` | `*Agent`, `*Service`, Spring bean | `@Transactional` by default on `*Agent` (opt out via `static transactional = false` / `@NotTransactional` / `@ReadOnly`); explicit on `*Service` | Validates `where` keys against cue record components, duration syntax (`lease`), and forbidden annotation combinations |
| `@SpaceNotify` | `*Agent`, `*Service`, Spring bean | Same as above | Validates `where` keys and duration attributes |
| `@BidFunction` | `*Agent`, `*Service`, Spring bean | Same as above | Validates `where` keys and duration attributes |
| `@Ballot` | `*Agent`, `*Service`, Spring bean | Same as above | Validates ballot parameter/return contract and durations |
| `@OnDecision` | `*Agent`, `*Service`, Spring bean | Same as above | Validates duration and verb compatibility |
| `@OrderedTake` | `*Agent`, `*Service`, Spring bean | Same as above | Validates `where` keys and `lease` duration |
| `@OnEstimate` | `*Agent`, `*Service`, Spring bean | Same as above | Validates duration and verb compatibility |
| `@Propose` | `*Agent`, `*Service`, Spring bean | Same as above | Validates `where` keys and durations |
| `@SpaceJoin` | `*Agent`, `*Service`, Spring bean | Same as above | Validates duration attributes |
| `@SpaceReduce` | `*Agent`, `*Service`, Spring bean | Same as above | Validates duration attributes |
| `@SpaceRef` / `@CapabilityRef` | `*Agent`, `*Service` (warns in controllers/taglibs, pointing to `SpaceAware`) | N/A (field injection) | Refused alongside verb annotations where disallowed |

Disable compile-time checks if needed with `-Dagentspaces.compileChecks=false`.

## Scripting, Worker Tier, and CLI Generators

### Application Commands (`agentspaces-grails`)

- `agentspaces-work` — runs the Grails context with `WebApplicationType.NONE` (no servlet container), binds agents, logs bound artefacts and spaces, and blocks until `SIGTERM`/`SIGINT` (draining cleanly via `AgentDrain`).
- `agentspaces-status [--json] [--timeout 30s]` — starts with no web tier and no agents bound, waits for join, and reports starter version, security profile, group members, AgentCards, space counts (`present`/`claimed`/`waiting`), and local card states.
- `agentspaces-space <space> [--group <g>] [--limit 50] [--payload]` — lists up to 500 entries newest-first (id, schema, writer, lease expiry, tags); payloads are omitted unless `--payload` is passed (capped at 2,000 chars each).
- `agentspaces-run <script> [args] [--with-agents]` — executes a Groovy 6 script inside a GORM session with `space`, `group`, `ctx`, `args`, and every bean bound by name. Enforces canonical symlink containment inside the application directory, logs the script's SHA-256, and refuses in `production` unless `grails.agentspaces.scripts.production: true`.

### Interactive Shell, Health, and GSP Tags

- **`ShellBindings`** exposes `space`, `group`, `ctx`, and all application beans to the Grails 9 JLine 4 shell.
- **`AgentSpacesHealthIndicator`** (`agentspaces` Boot health contributor) reports `OUT_OF_SERVICE` while joining or draining and `UP` once joined (`groups`, `viewSize`, `boundAgents`, and local card states with zero secrets).
- **`AgentSpacesTagLib`** (`<as:members/>`, `<as:cards/>`, `<as:cards local="true"/>`, `<as:spaces/>`, `<as:fleet/>`) renders `ConsoleView` and local card states with HTML escaping on every dynamic field.

### Generators (`agentspaces-grails-cli`)

- `create-agent <Name>` — creates `grails-app/agents/<pkg>/<Name>Agent.groovy` and Spock spec.
- `create-agentspaces-script <name> [--records <g:a:v>] [--env <VAR>] [--jar]` — creates a standalone Groovy 6 `FleetScript` satellite under `scripts/satellites/<name>.groovy` from `application.yml`, copying zero secrets or seeds (automatically emits the seedless `join` + `AGENTSPACES_BEACON_URL` form when `application.yml` configures a beacon, and with `--jar` also scaffolds a runnable Gradle `application` subproject under `satellites/<name>/`).
- `create-agentspaces-records <name>` — creates a pure Java 21 shared records subproject (`<name>-records/`) with a `WireRecordsTest` that refuses credential-named record components.
- `create-card <Name> [--from-domain <Domain>]` — creates `grails-app/cards/<pkg>/<Name>Card.groovy` and Spock spec (`--from-domain` generates a read-only `@AssetQuery` over simple domain properties with `@Limit` and zero `@AssetOperation`).
- `create-card-plugin <name>` — scaffolds a standalone Grails 9 card plugin project with one card, spec, and README.

## Authoring & Calling Cards (`agentspaces-grails-cards`)

Place cards under `grails-app/cards/*Card.groovy`:

- **AssetCard:** add `@AssetQuery` (automatically `@ReadOnly`) and `@AssetOperation` (automatically `@Transactional`) methods, plus `CardSettings settings` for per-card configuration under `grails.agentspaces.cards.<name>.*` and optional `static validate = [onHand: StockQuery]` command-object parameter validation.
- **ModelCard:** declare `static card = [kind: 'model', name: 'sku-classifier', task: 'classify']` and one `predict` method over request/response records carrying `String requestId`.
- **AppCard:** declare `static appCard = [kind: 'peer', name: 'stock-board', title: 'Stock Board']` on a controller mapped under `/apps/<name>/`.
- **Clients:** list logical card names under `grails.agentspaces.cards.clients` to inject `<camelName>Card` (`CardClient`) beans with dynamic issuer resolution and automatic failover across peers.

## Production Recipe (`mtls`)

### Grails Application (`grails-app/conf/application.yml`)

```yaml
environments:
  production:
    agentspaces:
      bind: 0.0.0.0:7841
      advertise: ${ORDERS_ADVERTISE}
      keystore: ${ORDERS_KEYSTORE}
      groups:
        - name: orders
          founding: ${ORDERS_FOUNDING_FILE}
          seeds: ${ORDERS_SEEDS}
    grails:
      agentspaces:
        required: true
        cards:
          advertised-url: ${ORDERS_PUBLIC_URL}
          rates:
            carrier-token: ${CARRIER_TOKEN}
```

### Standalone Satellite Worker (`mtls`)

Run generated satellites with `AGENTSPACES_PROFILE` unset (defaults to `mtls`), `AGENTSPACES_CONFIG` pointing to the satellite's keystore and signed founding file, and any external API tokens provided strictly through environment variables:

```bash
export AGENTSPACES_CONFIG=/etc/orders/label-printer.properties
export AGENTSPACES_FOUNDING=/etc/orders/orders-v1.founding
export AGENTSPACES_SEEDS=orders-app-1.internal:7841
export PRINTER_API_TOKEN="${PRINTER_API_TOKEN}"
groovy scripts/satellites/label-printer.groovy
```

A missing required environment variable exits immediately with status `2` naming the variable. Sending `SIGTERM` or `SIGINT` stops take loops cleanly and lets any held take lease lapse without losing work.

## Measured Baseline (`test-apps/basic`, JDK 25 / Grails `9.0.0-M1`)

- **`agentspaces-status --json` latency (`StatusTimingSpec`):** ~7 ms on a joined peer (budget: `< 3,000 ms`).
- **Idle heap & bindings (`StartupBenchSpec`):** ~113 MiB live JVM heap with 3 bound agents and 1 active `SpaceEventBridge` subscription.
- **Idle traffic parity (`ParitySpec`):** 0 extra space entries written at idle beyond configured subscriptions.

## Build & Verify

```bash
./gradlew check
```

## License

Apache License 2.0 — see [LICENSE](LICENSE) and [NOTICE](NOTICE).
