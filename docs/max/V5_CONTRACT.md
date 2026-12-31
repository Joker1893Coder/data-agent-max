# Data Agent Max v5 contract

## Scope and shared controls

New resources/workspaces:

- `cluster_ops` / `#/cluster-ops`: ecosystem monitoring, alerts, diagnosis, tuning, scheduled inspection.
- `assets` / `#/assets`: unified asset 360, ownership, certification, quality, lineage, issue workflow.
- `modeling` / `#/modeling`: Kimball, Snowflake and Data Vault model development.
- `orchestration` / `#/orchestration`: Airflow/DolphinScheduler integration, workflows, dependencies, runs and operations.
- `ai_scenarios` / `#/ai-scenarios`: reusable intelligent analytics scenarios and measured evaluations.

Permission catalog becomes 29 resources × 14 actions = 406 policies. ADMIN is allowed everything. All endpoints must be explicitly mapped and unknown endpoints fail closed. Existing owner, domain and regional RLS remain in force. Every list uses accessible pagination and PageResponse where available.

No external connector is allowed to report success without a real HTTP/JDBC response. DEMO metrics, DAGs, assets and AI results are explicitly labelled. Mutations have current user, timestamp, status and audit evidence. Passwords/tokens are write-only and encrypted. Non-loopback URLs require HTTPS; redirects are disabled; timeouts and safe errors are mandatory.

## 1. Cluster operations

Tables: `cluster_monitor_source`, `cluster_metric`, `cluster_alert`, `cluster_diagnosis`, `cluster_inspection`, `cluster_inspection_schedule`.

APIs:

- `GET /api/cluster-ops/overview`; `GET /api/cluster-ops/clusters/{id}/metrics`; `POST /api/cluster-ops/clusters/{id}/collect`.
- `GET /api/cluster-ops/clusters/{id}/alerts`; `POST /api/cluster-ops/clusters/{id}/diagnose`.
- `POST /api/cluster-ops/clusters/{id}/inspections`; `GET /api/cluster-ops/inspections`; `GET /api/cluster-ops/inspections/{id}/download`.
- `GET /api/cluster-ops/recommendations`; `POST /api/cluster-ops/recommendations/{id}/acknowledge`.
- `PUT /api/cluster-ops/clusters/{id}/schedule`; `POST /api/cluster-ops/clusters/{id}/metrics` for bounded explicit metric ingestion.
- `GET/POST /api/cluster-ops/sources`; `DELETE /api/cluster-ops/sources/{id}`.

Support the existing generic cluster registry (CDH and other technologies). Metrics have node/service, name, value, unit, timestamp and source. Prometheus collection uses bounded allow-listed queries and returns actual samples. No metric endpoint means CONFIG_REQUIRED, not fabricated monitoring. Diagnoses are deterministic threshold/correlation findings with severity, evidence and tuning recommendation; acknowledgement does not apply changes. Inspection reports summarize availability, capacity, health, active alerts, findings, recommendations and evidence, downloadable as HTML. Scheduler claims due inspections atomically and never duplicates the same due timestamp.

## 2. Unified assets and governance

Tables: `asset_record`, `asset_issue`, `asset_issue_event`, `asset_review`, `asset_subscription`.

APIs:

- `GET /api/assets`; `GET /api/assets/overview`; `GET /api/assets/{assetType}/{id}`; `POST /api/assets/sync`.
- `PUT /api/assets/{assetType}/{id}` for owner/domain/tags/certification/description metadata.
- `GET/POST /api/assets/issues`; `PUT /api/assets/issues/{id}`; `POST /api/assets/issues/{id}/events`.
- `GET/POST /api/assets/{assetType}/{id}/reviews`; `POST /api/assets/{assetType}/{id}/subscribe`; `DELETE /api/assets/{assetType}/{id}/subscribe`.

Asset sync unifies Hive tables, local business tables and semantic views into asset_record with stable source/key identity. Detail returns 360 metadata, columns/policies where available, quality, lineage, owner/domain, certification, issue counts and review history. Health score has explainable components and never hides quality errors. Issues support severity, assignee, due date, OPEN/IN_PROGRESS/RESOLVED/VERIFIED/CLOSED and append-only event history. Reviews and certification are persisted, not just a badge. Sync is idempotent and preserves human metadata. DEMO issues are clearly labelled.

## 3. Warehouse modeling

Tables: `model_project`, `model_entity`, `model_relation`, `model_generation`, `model_validation`.

APIs:

- `GET/POST /api/modeling/projects`; `PUT/DELETE /api/modeling/projects/{id}`.
- `GET /api/modeling/projects/{id}`; `POST /api/modeling/projects/{id}/entities`; `PUT/DELETE /api/modeling/entities/{id}`.
- `POST /api/modeling/projects/{id}/relations`; `DELETE /api/modeling/relations/{id}`.
- `POST /api/modeling/projects/{id}/validate`; `POST /api/modeling/projects/{id}/auto-design`.
- `POST /api/modeling/projects/{id}/generate`; `GET /api/modeling/generations/{id}/download`.

Methods: KIMBALL, SNOWFLAKE, DATA_VAULT. Entity attributes include fields, keys, grain, source mapping, classification and description. Data Vault supports HUB/LINK/SATELLITE, business/hash keys, load timestamp and record source. Validation covers duplicate identifiers, grain/keys, orphan/cyclic relations, invalid Data Vault references and incomplete fact definitions. Generation supports H2/POSTGRESQL/HIVE dialects and produces safe DDL/documentation, but never auto-executes it. Auto-design inspects actual source metadata and records assumptions. DEMO includes one project per method, with editable entities/relations and generated examples.

## 4. Orchestration and task lineage

Tables: `orchestration_connection`, `workflow`, `workflow_task`, `workflow_dependency`, `workflow_run`, `workflow_operation`.

APIs:

- `GET/POST /api/orchestration/connections`; `PUT/DELETE /api/orchestration/connections/{id}`; `POST /api/orchestration/connections/{id}/test`; `POST /api/orchestration/connections/{id}/sync`.
- `GET/POST /api/orchestration/workflows`; `PUT/DELETE /api/orchestration/workflows/{id}`; `GET /api/orchestration/workflows/{id}`.
- `POST /api/orchestration/workflows/{id}/tasks`; `PUT/DELETE /api/orchestration/tasks/{id}`.
- `POST /api/orchestration/workflows/{id}/dependencies`; `DELETE /api/orchestration/dependencies/{id}`.
- `POST /api/orchestration/workflows/{id}/publish|enable|disable|retry|offline`.
- `POST /api/orchestration/tasks/{id}/retry-downstream`; `GET /api/orchestration/workflows/{id}/runs`; `GET /api/orchestration/workflows/{id}/lineage`.
- `POST /api/orchestration/workflows/{id}/plan`.

Workflow/task/dependency persistence validates DAG acyclicity and duplicate edges. Task lineage parses only QueryGuard-accepted SQL metadata; it never executes task SQL during parsing. Lifecycle and retry operations record every action. Current external connectors support real read-only test/sync. Airflow mutations may call explicit versioned APIs when configured; unsupported DolphinScheduler mutations return UNSUPPORTED_REMOTE_OPERATION. DEMO and unconfigured operations are dryRun-only and never claim remote state changed. Downstream retry returns the actual topologically affected tasks and preserves old runs. Intelligent plan returns staged nodes/dependencies/assumptions for review, not automatic publication.

## 5. AI scenarios and commercial research

Tables: `ai_scenario`, `ai_scenario_run`, `ai_evaluation`.

APIs:

- `GET /api/ai-scenarios`; `GET /api/ai-scenarios/capabilities`.
- `POST /api/ai-scenarios/{code}/run`; `GET /api/ai-scenarios/runs`.
- `POST /api/ai-scenarios/evaluate`; `GET /api/ai-scenarios/evaluations`.

Scenarios include root cause, trend, comparison, TopN, forecast, compliance/RAG and report generation. Runs reuse AgentTaskService, ChatService, ForecastService and RagService with current user/domain and evidence. Responses include run ID, status, answer, task/trace IDs, citations and limitations. Evaluation executes explicit golden questions, records actual success/error/latency and never converts local results into remote-model accuracy claims. Commercial research maps useful capabilities from ThoughtSpot, Power BI Copilot, Snowflake Cortex, Databricks Genie, Tableau and domestic BI products without claiming equivalence or unsupported integration.

## Proof requirements

- Unit/integration tests for metric threshold/diagnosis/report/schedule, asset sync/workflow/score, all three modeling methods/DDL safety/validation, DAG cycle/downstream retry/connector safety, and AI scenario routing/evaluation/ownership.
- Frontend functions, 29×14 permission catalog, versioned ES modules and all list pagination.
- Browser acceptance of all five workspaces, real inspection download, asset workflow, model generation, DAG downstream retry and AI scenario execution.
- Documentation clearly distinguishes local deterministic capabilities, external connector requirements, DEMO data and commercial product gaps.
