# Camunda Odoo Connector

[![Compatible with: Camunda 8.8](https://img.shields.io/badge/Compatible%20with-Camunda%208.8-26d07c)](https://docs.camunda.io/)
[![Odoo Version](https://img.shields.io/badge/Odoo-19.0%20%7C%2020.0-714B67)](https://www.odoo.com/)
[![Camunda Marketplace](https://img.shields.io/badge/Camunda-Marketplace-fc5d0d)](https://marketplace.camunda.com/listings/odoo-connector/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

A **production-ready** Camunda 8 Connector for integrating with **Odoo 19 & 20 External JSON-2 API** (`/json/2/{model}/{method}`). This connector enables reliable bi-directional communication between Camunda workflows and Odoo ERP systems.

> **Camunda Marketplace:** This connector is listed on the [Camunda Marketplace](https://marketplace.camunda.com/listings/odoo-connector/). Note that installing via Camunda Marketplace clones/uses the connector directly rather than starring or forking this GitHub repository, so GitHub stars/forks do not reflect total Marketplace adoption.

![Odoo Connector Banner](Resources/Banner.png)

## Compatibility Matrix

| Component | Supported Version | Notes |
|-----------|-------------------|-------|
| **Camunda 8** | `8.8` (Connectors SDK `8.8.15`) | SaaS and Self-Managed; task type `io.camunda:odoo-outbound:1` |
| **Odoo** | `19.0` & `20.0` | External JSON-2 API (`POST /json/2/{model}/{method}`) |
| **Java** | `21` LTS | Required for building from source |
| **Maven** | `3.8+` | Required for building from source |

## Features

### Outbound Connector (Camunda → Odoo)
- **CRUD Operations**: Create, Read, Update, Delete records in any Odoo model
- **Search & Safe Pagination**: Query records with domain filters, optional `limit`/`offset` (defaults to `limit=100` on `SEARCH`/`SEARCH_READ` to avoid unbounded fetches), and sorting
- **Search & Read**: Combined search and read in a single operation
- **Multi-Company Context**: Optional `company_id` field sets `context.allowed_company_ids` and `context.company_id` to prevent Odoo `AccessError`
- **Custom Methods**: Execute any custom Odoo model method via `CALL_METHOD`
- **Robust Error Handling & Retries**: Exponential backoff with `Retry-After` support for HTTP `429` and transient `502`/`503`/`504` responses, plus actionable `ConnectorException` errors for HTTP `401`/`403` (including 90-day API key expiry guidance)
- **Full JSON-2 API Support**: Uses Odoo 19 & 20's External JSON-2 API

### Inbound Connector (Odoo → Camunda)
- **Polling Mode (Primary)**: Periodically poll Odoo 19 & 20 for new/modified records with robust deduplication.
- **Broker-Level Deduplication**: Uses unique `messageId` to ensure "Exactly-Once" process execution.
- **Flexible BPMN Support**: Includes templates for Start Events (Message/Simple), Intermediate Catch, and Boundary Events.
- **Custom Filters**: Leverage Odoo domain syntax to monitor specific record states.
- **Multi-model Support**: Monitor any Odoo model (e.g., `sale.order`, `res.partner`).

## Requirements

- **Camunda 8.8** (Self-Managed or SaaS) — Connectors Runtime `8.8.x` (built against `8.8.15`)
- **Odoo 19 or Odoo 20** with External JSON-2 API enabled (Custom pricing plan on Odoo Online)
- **Java 21 LTS** or higher (for building from source)
- **Maven 3.8+** (for building from source)

## Installation

### Option 1: Install from Camunda Marketplace (Recommended)

Visit the [Odoo Connector on Camunda Marketplace](https://marketplace.camunda.com/listings/odoo-connector/) to add the connector directly to your Camunda 8 environment.

### Option 2: Download Pre-built JARs

Download the latest releases (starting with `v1.1.0`) from the [Releases](https://github.com/Tehuti-Projects/Odoo-19-Camunda-8-Connector/releases) page.

### Option 3: Build from Source

```bash
# Clone the repository
git clone https://github.com/Tehuti-Projects/Odoo-19-Camunda-8-Connector.git
cd Odoo-19-Camunda-8-Connector

# Build and test outbound connector
mvn -f odoo-outbound-connector/pom.xml clean package

# Build and test inbound connector
mvn -f odoo-inbound-connector/pom.xml clean package
```

### Deployment

#### Self-Managed (Helm)
Add the connector JARs to your Connector Runtime using `LOADER_PATH`:

```yaml
connectors:
  extraEnv:
    - name: LOADER_PATH
      value: "/opt/custom-connectors/"
  extraVolumeMounts:
    - name: custom-connectors
      mountPath: /opt/custom-connectors
  extraVolumes:
    - name: custom-connectors
      hostPath:
        path: /path/to/connector-jars
```

#### Docker
```bash
docker run -d \
  -v /path/to/connectors:/opt/custom-connectors \
  -e LOADER_PATH=/opt/custom-connectors \
  camunda/connectors-bundle:8.8.15
```

## Configuration

### Odoo API Key Setup & 90-Day Rotation

1. Use a dedicated integration bot user in Odoo with least-privilege access rights and the required company assignments.
2. Navigate to **My Profile / Preferences → Account Security → New API Key** (or **Settings → Users & Companies → Users → [User] → API Keys**).
3. Ensure the key includes the **`rpc`** scope (required for External JSON-2 API calls) and copy the key immediately — Odoo shows it only once.
4. Store the key in a Camunda secret (for example `{{secrets.ODOO_API_KEY}}`). Never hardcode keys in BPMN diagrams.

> **90-Day API Key Rotation Note:** Starting with Odoo 18/19/20, non-persistent API keys expire after **90 days (3 months)** by default (`api_key_duration`). Schedule regular secret rotation before expiration; only administrators with Settings access can create persistent keys. When a key expires, Odoo returns HTTP `401`, which this connector surfaces as a `ConnectorException` with error code `ODOO_AUTH_ERROR` and actionable rotation guidance.

### Element Templates

Copy the element templates from `element-templates/` to your Camunda Modeler:
- **Windows**: `%APPDATA%\camunda-modeler\resources\element-templates\`
- **macOS**: `~/Library/Application Support/camunda-modeler/resources/element-templates/`
- **Linux**: `~/.config/camunda-modeler/resources/element-templates/`

## Usage

### Outbound Connector

#### Authentication
| Property | Description |
|----------|-------------|
| `url` | Odoo instance URL (e.g., `https://mycompany.odoo.com`) |
| `database` | Odoo database name |
| `apiKey` | API key for authentication |

#### Operations

##### CREATE - Create a new record
```json
{
  "operation": "CREATE",
  "model": "res.partner",
  "values": {
    "name": "Acme Corporation",
    "email": "info@acme.com",
    "is_company": true
  }
}
```

##### READ - Read records by IDs
```json
{
  "operation": "READ",
  "model": "res.partner",
  "recordIds": [1, 2, 3],
  "fields": ["name", "email", "phone"]
}
```

##### SEARCH - Find records matching criteria
```json
{
  "operation": "SEARCH",
  "model": "res.partner",
  "domain": [["is_company", "=", true]],
  "limit": 10,
  "offset": 0,
  "order": "name ASC"
}
```

##### SEARCH_READ - Search and read in one call
```json
{
  "operation": "SEARCH_READ",
  "model": "res.partner",
  "domain": [["customer_rank", ">", 0]],
  "fields": ["name", "email"],
  "limit": 50,
  "offset": 0,
  "company_id": 1
}
```
> If `limit` is omitted on `SEARCH` or `SEARCH_READ`, the connector defaults to `limit: 100` to prevent unbounded fetches. Passing optional `company_id` automatically sets `context.allowed_company_ids` and `context.company_id` for multi-company Odoo instances (without overriding explicit `context` keys).

##### UPDATE - Update existing records
```json
{
  "operation": "UPDATE",
  "model": "res.partner",
  "recordIds": [42],
  "values": {
    "phone": "+1-555-0123"
  }
}
```

##### DELETE - Delete records
```json
{
  "operation": "DELETE",
  "model": "res.partner",
  "recordIds": [42]
}
```

##### CALL_METHOD - Call custom methods
```json
{
  "operation": "CALL_METHOD",
  "model": "sale.order",
  "methodName": "action_confirm",
  "recordId": 100
}
```

#### Response Format
```json
{
  "operation": "CREATE",
  "model": "res.partner",
  "success": true,
  "createdId": 42,
  "primaryResult": 42
}
```

### Inbound Connector

#### Polling Mode
The connector monitors Odoo models at regular intervals. It generates a unique `messageId` in the format `odoo-{model}-{recordId}-{eventType}` to prevent duplicates.

| Property | Description |
|----------|-------------|
| `model` | Odoo model to monitor (e.g., `sale.order`) |
| `pollingInterval` | Interval in seconds (default: 30) |
| `domain` | Optional filter domain (Polish notation) |
| `trackingField` | Field to track changes (default: `write_date`) |
| `messageName` | Unique name for the message (required for Message Start/Catch) |

## Element Templates

| Template | Type | Description |
|----------|------|-------------|
| `odoo-outbound-connector.json` | Service Task | Outbound operations (CRUD, Search, Execute) |
| `odoo-polling-connector-message-start-event.json` | Message Start | **Recommended.** Starts process with Exactly-Once guarantees. |
| `odoo-polling-connector-start-event.json` | Start Event | Simple start event (No message required). |
| `odoo-polling-connector-intermediate.json` | Intermediate Catch | Pauses process until a specific Odoo event occurs. |
| `odoo-polling-connector-boundary.json` | Boundary Event | Interrupts activity when an Odoo event occurs. |

## Domain Filter Syntax

Odoo uses a Polish notation (prefix) domain syntax:

```json
// Simple condition
[["field", "operator", "value"]]

// AND (implicit)
[["field1", "=", "value1"], ["field2", ">", 10]]

// OR
["|", ["field1", "=", "A"], ["field1", "=", "B"]]

// NOT
["!", ["active", "=", false]]

// Complex
["&", "|", ["state", "=", "draft"], ["state", "=", "sent"], ["amount", ">", 1000]]
```

### Common Operators
| Operator | Description |
|----------|-------------|
| `=` | Equals |
| `!=` | Not equals |
| `>`, `<`, `>=`, `<=` | Comparisons |
| `like` | Pattern match (% wildcards) |
| `ilike` | Case-insensitive pattern match |
| `in` | Value in list |
| `not in` | Value not in list |
| `child_of` | Hierarchical child |

## Error Handling

The connector provides structured error responses:

```json
{
  "success": false,
  "error": "[422] werkzeug.exceptions.UnprocessableEntity: ...",
  "errorName": "werkzeug.exceptions.UnprocessableEntity",
  "statusCode": 422
}
```

### Common Error Codes
| Code | Behavior | Description |
|------|----------|-------------|
| `401` | Throws `ConnectorException` (`ODOO_AUTH_ERROR`) | Invalid or expired API key (Odoo 19/20 non-persistent keys expire after 90 days) |
| `403` | Throws `ConnectorException` (`ODOO_PERMISSION_ERROR`) | Access denied — verify `rpc` scope, user permissions, and `company_id` / `allowed_company_ids` |
| `404` | Returns `OdooResult` (`success: false`) | Model or record not found |
| `422` | Returns `OdooResult` (`success: false`) | Validation error (check required fields) |
| `429`, `502`–`504` | Retried with exponential backoff (honors `Retry-After`) | Odoo Cloud rate limits or transient gateway/service errors |
| `500` | Returns `OdooResult` (`success: false`, not retried) | Odoo server error (not retried to avoid duplicate writes) |

## Secrets Management

Use Camunda secrets for sensitive values:

```
{{secrets.ODOO_API_KEY}}
```

Configure in Connector Runtime:
```yaml
env:
  - name: CAMUNDA_CONNECTORS_SECRETPROVIDER_ENVIRONMENT_PREFIX
    value: "CONNECTOR_"
  - name: CONNECTOR_ODOO_API_KEY
    value: "your-api-key"
```

## Contributing

Contributions are welcome! Please read our [Contributing Guide](CONTRIBUTING.md) for details.

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/amazing-feature`)
3. Commit your changes (`git commit -m 'Add amazing feature'`)
4. Push to the branch (`git push origin feature/amazing-feature`)
5. Open a Pull Request

## License

This project is licensed under the Apache License 2.0 - see the [LICENSE](LICENSE) file for details.

## Support

- 📖 [Odoo External API Documentation](https://www.odoo.com/documentation/19.0/developer/reference/external_api.html)
- 📖 [Camunda Connectors Documentation](https://docs.camunda.io/docs/components/connectors/introduction/)
- 🐛 [Issue Tracker](https://github.com/Tehuti-Projects/Odoo-19-Camunda-8-Connector/issues)

## Acknowledgments

- Built with [Camunda Connectors SDK](https://github.com/camunda/connectors)
- Powered by [Odoo](https://www.odoo.com/) ERP

---

Made with ❤️ by [Tehuti Projects](https://tehutiprojects.com)
