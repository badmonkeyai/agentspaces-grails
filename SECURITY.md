# Security Policy

AgentSpaces Grails provides Apache Grails 9 integration and card authoring plugins over `agentspaces-spring-boot-starter`, `agentspaces-groovy`, `agentspaces-connect-core`, and `agentspaces-discovery`. It adds no wire protocol behaviour of its own and inherits the signed, self-certifying peer and warrant security model of AgentSpaces core (`SPEC §11`).

## Reporting a Vulnerability

Please report suspected vulnerabilities **privately** via GitHub Security Advisories or email `oss [at] badmonkey.ai`.

Do not open public issues for suspected security vulnerabilities or disclose exploit details before a fix is released. We acknowledge reports within five business days and coordinate disclosure with reporters.

## Security Guarantees in Scope

- Production defaults never downgrade to `dev-local` (`DevDefaults` applies only in `development` and `test`).
- `agentspaces-run` enforces canonical symlink containment inside the application root and requires explicit opt-in (`grails.agentspaces.scripts.production: true`) in `production`.
- `AgentSpacesTagLib` HTML-escapes all dynamic values and never renders entry payloads or configuration values.
- `CardSettings`, `CardRegistry`, `AgentSpacesHealthIndicator`, and `agentspaces-status` never emit secrets or setting values into card advertisements, logs, health responses, or status output.
- Generated satellites never copy seeds or secrets from `application.yml`.
- Production card publication requires a persistent peer identity (`agentspaces.keystore`) unless explicitly overridden.

## Supported Versions

During `0.x`, only the latest minor release receives security fixes.
