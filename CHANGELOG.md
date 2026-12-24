# Changelog

All notable changes to the Camunda Odoo Connector are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.1.0] - 2026-12-24

### Added
- **Multi-company context support (`company_id`)**: Optional `company_id` input field on the outbound connector (and Element Template v2) populates `context.allowed_company_ids` and `context.company_id` without overriding explicit keys passed in `context`, preventing Odoo `AccessError` in multi-company instances.
- **Safe pagination defaults**: `OdooApiClient.DEFAULT_SEARCH_LIMIT` (`100`) is now applied when `limit` is omitted on `SEARCH` and `SEARCH_READ` operations so workflows do not unintentionally fetch unbounded datasets. Added validation rejecting negative `limit`/`offset` and non-positive `company_id`.
- **Exponential backoff with `Retry-After` support**: HTTP `429` and transient `502`/`503`/`504` responses (plus network `IOException`s) now retry with exponential backoff capped at 15 seconds while honoring numeric `Retry-After` headers. HTTP `500` is intentionally not retried to avoid duplicating non-idempotent writes.
- **Unit test suites (JUnit 5 + Mockito + AssertJ)**: Added unit tests in both `odoo-outbound-connector` (`OdooApiClientTest`, `OdooRequestTest`, `OdooOutboundFunctionTest`) and `odoo-inbound-connector` (`OdooPollingClientTest`).
- **GitHub Actions CI**: Added `.github/workflows/ci.yml` running `mvn test` and `mvn package` on Java 21 LTS (Temurin) for both modules on pushes and pull requests.
- **Release & OSS documentation**: Added `CHANGELOG.md`, updated `README.md` with Camunda Marketplace link, compatibility matrix, 90-day Odoo API key rotation guidance, and updated `CONTRIBUTING.md`.

### Changed
- **Camunda 8.8 compatibility**: Aligned `io.camunda.connector` dependencies in both modules from `8.9.0-alpha3` to stable `8.8.15` (the latest `8.8.x` release resolvable from public Maven Central without commercial Camunda Artifactory credentials required by `8.8.16+` Spring patches), `camunda-process-test-spring` to `8.8.29`, `jackson-databind` to `2.22.0`, `slf4j-api` to `2.0.20`, `spring-context` to `6.2.19`, `junit-jupiter` to `5.14.4`, `assertj-core` to `3.27.7`, and `mockito` to `5.23.0`.
- **Artifact version**: Bumped both modules from `1.0.0-SNAPSHOT` to `1.1.0`.
- **Outbound error mapping (HTTP 401/403)**: `OdooOutboundFunction` now throws actionable `ConnectorException` errors with BPMN error codes `ODOO_AUTH_ERROR` (HTTP 401, with 90-day Odoo API key expiration & rotation guidance) and `ODOO_PERMISSION_ERROR` (HTTP 403, with `rpc` scope, permission, and multi-company `company_id` guidance). Non-401/403 errors continue returning structured `OdooResult.error(...)` for backward compatibility.
- **Resilient request parsing**: `OdooRequest` now parses numeric strings and blank values for `limit`, `offset`, and `company_id` (also accepting `companyId` alias), as well as JSON string input for `context`.
- **Outbound Element Template (`io.camunda.connector.Odoo.Outbound`)**: Bumped template `version` from `1` to `2` while keeping all existing bindings and task type (`io.camunda:odoo-outbound:1`) unchanged. Added optional `company_id` field and clarified `limit`, `offset`, `authentication.apiKey`, and `errorExpression` descriptions.
- **Inbound Polling Client**: Updated `User-Agent` to `Camunda-Odoo-Polling/1.1` and added actionable HTTP 401/403 error messages aligned with Odoo 19/20.
- **Documentation fix**: Corrected `EXECUTE` example in `README.md` to match the implemented `CALL_METHOD` operation.

### Fixed
- Previously unused `errorCode` branch in `OdooOutboundFunction.handleApiException` now throws `ConnectorException` for authentication and permission errors.

## [1.0.0] - 2025-10-01

### Added
- Initial release of Camunda 8 Outbound Connector (`io.camunda:odoo-outbound:1`) for Odoo 19 External JSON-2 API (`/json/2/{model}/{method}`).
- Initial release of Camunda 8 Inbound Polling Connector (`io.camunda:odoo-inbound-polling:1`) with broker-level `messageId` deduplication and BPMN element templates.
- Handcrafted Camunda Modeler element templates for outbound and inbound events.
