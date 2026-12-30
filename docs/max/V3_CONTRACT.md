# Data Agent Max v3 contract

## Pagination
- All list APIs accept optional `page` (1-based) and `size` (1..200) and may return `{items,page,size,total,totalPages}`. Legacy callers without these parameters retain arrays where already used.
- Frontend every table/card list uses a common accessible Pagination component with page numbers, previous/next, total and page-size selector. Default 10 or 20 rows. Filter changes reset to page 1.
- Audit, quality results, Hive tables, glossary and clusters must implement real server pagination/counts; no COUNT(*) user SQL injection.

## Clusters
- `GET/POST /api/clusters` with optional page/size; `PUT/DELETE /api/clusters/{id}`.
- `GET /api/clusters/{id}/nodes`, `/services`, `/operations` with optional page/size.
- `POST /api/clusters/{id}/test` -> real management connection test or explicit CONFIG_REQUIRED/UNAVAILABLE.
- `POST /api/clusters/{id}/start|stop|restart` -> operation records with `dryRun=true` in all cases. This version has no real mutation executor, even when a Cloudera Manager read connection is configured; `dryRun=false` is rejected and no response may claim actual service state changed.
- `POST /api/clusters/{id}/sync` -> Cloudera Manager API v19 hosts/services import; transaction, timeout, secret-safe errors, idempotent.
- Fields: cluster `{id,name,clusterType,version,description,managementUrl,managementUsername,owner,environment,status,lastCheckStatus,lastCheckMessage,lastCheckAt,tags,createdAt,updatedAt}`; password write-only.
- Node `{id,clusterId,hostname,roles,status,cpuCores,memoryGb,diskGb,rack,agentVersion,lastHeartbeatAt,enabled}`.
- Service `{id,clusterId,serviceName,serviceType,status,version,haEnabled,configJson,lastCheckAt}`.
- Operation `{id,clusterId,operationType,target,status,dryRun,operatorId,detail,startedAt,finishedAt}`.
- Permission resource `clusters` with actions view/create/edit/delete/test/manage/sync. ADMIN immutable all; engineer view/sync; steward view.

## Column governance
- `GET /api/hive/tables/{id}/columns` -> merged physical columns + policy `{description,sensitivity,termCode,owner,reviewStatus,qualityScore,tags}`.
- `PUT /api/hive/tables/{id}/columns/{columnName}` body `{description,sensitivity,termCode,owner,reviewStatus,qualityScore,tags}` -> upsert hive_column_policy, validate physical column.
- `GET /api/hive/column-lineage?datasourceId=&table=` -> column edges. `POST` body `{datasourceId,sourceDatabase,sourceTable,sourceColumn,targetDatabase,targetTable,targetColumn,expression,transformType}`. `DELETE /api/hive/column-lineage/{id}`.
- Column edges validate actual physical columns, reject self-mapping/cycles, preserve manual source; no claim automatic Hive Hook lineage.
- Demo: 50 column policies with PUBLIC/INTERNAL/SENSITIVE/RESTRICTED and 30 column edges, explicitly demo/manual.

## UX
- ADMIN sees and can use every read/write operation. Other roles remain restricted by role_policy and owner/RLS.
- Modern commercial layout: compact sticky page toolbar, filter panel, clear data density, meaningful empty/loading/error states, accessible pagination, responsive tables and no arbitrary inline script.
