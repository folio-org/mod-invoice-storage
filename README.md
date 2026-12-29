# mod-invoice-storage

Copyright (C) 2019-2023 The Open Library Foundation

This software is distributed under the terms of the Apache License,
Version 2.0. See the file "[LICENSE](LICENSE)" for more information.

## Introduction

This is the Invoice storage module.

*NOTE*: This module requires postgresql v10 or later
 
## Additional information

### Kafka domain event pattern
The pattern means that every time when a domain entity is created/updated a message is posted to kafka topic.
Currently, domain events are supported for orders, order lines and pieces The events are posted into the following topics:

- `ACQ_ORDER_CHANGED` - for orders
- `ACQ_ORDER_LINE_CHANGED` - for order lines
- `ACQ_PIECE_CHANGED` - for pieces

The event payload has the following structure:
```json5
{
  "id": "12bb13f6-d0fa-41b5-b0ad-d6561975121b",
  "action": "CREATED|UPDATED|DELETED",
  "userId": "1d4f3f6-d0fa-41b5-b0ad-d6561975121b",
  "eventDate": "2024-11-14T10:00:00.000+0000",
  "actionDate": "2024-11-14T10:00:00.000+0000",
  "entitySnapshot": { } // entity being either: order, orderLine, piece
}
```

Default value for all partitions is 1.
Kafka partition key for all the events is entity id.

### Calendar-based notifications
The module consumes `NOTIFICATION_CALENDAR_TRIGGER` events from mod-notification-center, finds the invoices
(regardless of status) whose payment is due on one of the event's target dates, and publishes
them to `NOTIFICATION_CALENDAR_MATCH`, one event per page of invoices.

| Name                      | Default value | Description                                              |
|---------------------------|---------------|----------------------------------------------------------|
| CALENDAR_MATCH_CHUNK_SIZE | 500           | Number of invoices in one `NOTIFICATION_CALENDAR_MATCH` event |

### Kafka consumers in a mixed-version deployment
Several versions of the module can run in one cluster, each serving its own tenants. The consumer groups contain the exact
module id (`mod-invoice-storage-<MODULE_VERSION>`), so every version receives all events, and with the tenant filter enabled it
processes only the events of the tenants entitled to it. The events must have the `x-okapi-tenant` or `folio.tenantId` header.

| Consumer | Consumer group |
|---|---|
| Calendar trigger | `NOTIFICATION_CALENDAR_TRIGGER.<module id>` |

A new module version starts with new consumer groups. All consumers use `earliest`, so a new group also reads the events
that are still retained in the topics.

| Environment variable | Default value | Description |
|---|---|---|
| `MODULE_VERSION` | Version from `pom.xml` | Exact module version including the CI build number. Must exactly match the `MODULE_VERSION` of the associated sidecar. The default has no build number, so the variable is required when the tenant filter is enabled: the module does not start without it. |
| `OKAPI_URL` | `http://okapi:9130` | URL of the sidecar container, used to look up the entitled tenants. |
| `KAFKA_TENANT_FILTER_ENABLED` | `false` | Set to `true` to enable tenant-aware Kafka filtering. |
| `KAFKA_TENANT_FILTER_TENANT_DISABLED_STRATEGY` | `SKIP` | Strategy applied when a message's tenant is not entitled to this module version. Supported values: `ACCEPT`, `SKIP`, `FAIL`. |
| `KAFKA_TENANT_FILTER_ALL_TENANTS_DISABLED_STRATEGY` | `FAIL` | Strategy applied when no tenants are entitled to this module version. Must be set to `SKIP` in mixed-version environments. |
| `KAFKA_TENANT_FILTER_ENTITLEMENT_REFRESH_INTERVAL_SECONDS` | `900` | Interval, in seconds, for refreshing the entitlement cache from the sidecar. |
| `KAFKA_TENANT_FILTER_ENTITLEMENT_LOOKUP_TIMEOUT_SECONDS` | `5` | Timeout, in seconds, for an entitlement lookup request to the sidecar. |

### Issue tracker

See project [MODINVOSTO](https://issues.folio.org/browse/MODINVOSTO)
at the [FOLIO issue tracker](https://dev.folio.org/guidelines/issue-tracker).

### Other documentation

Other [modules](https://dev.folio.org/source-code/#server-side) are described,
with further FOLIO Developer documentation at
[dev.folio.org](https://dev.folio.org/)
