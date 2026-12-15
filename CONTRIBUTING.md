# Contributing to AgentSpaces Grails

Thank you for your interest in contributing. AgentSpaces Grails is an Apache 2.0 project from Bad Monkey, Inc., and everything in this repository stays Apache 2.0.

This repository holds the Apache Grails 9 plugins (`agentspaces-grails`, `agentspaces-grails-cards`, `agentspaces-grails-cards-examples`, `agentspaces-grails-cli`, `agentspaces-grails-testing`) layered cleanly over `agentspaces-spring-boot-starter` and `agentspaces-groovy`.

## Before You Start

- **Questions and ideas** are welcome as GitHub issues.
- **Security issues** must not be filed as public issues. See [SECURITY.md](SECURITY.md) for private reporting.
- **Code of conduct:** by participating you agree to the [Code of Conduct](CODE_OF_CONDUCT.md).

## Architectural Rules

- **Layer on the public seams only.** Neither `plugin` nor `cards` may import internal peering, transport, or wire packages (`PluginArchitectureTest` and `CardsArchitectureAndShapesTest` enforce this with ArchUnit).
- **Let `grails-bom` manage Groovy and Spock.** Never pin Groovy or Spock versions manually; rely on `org.apache.grails:grails-bom`.
- **Keep every bean replaceable.** Every auto-configured bean carries `@ConditionalOnMissingBean`, and every additive feature carries a `grails.agentspaces.*` toggle.
- **No internal domain names.** Keep all sources, tests, generated templates, and docs in neutral domains (orders, shipments, inventory). `PublicTextTest` enforces this on every build.
- **No new card fields or kinds.** `agentspaces-grails-cards` uses only the core card records unchanged.

## Building and Testing

```bash
./gradlew check
```

Every change should include a Spock unit or `@Integration` test proving the behaviour over real loopback peers where applicable. Sign off your commits (DCO).
