# Data Agent Max v4 contract

## Product modules and authorization

Seven new resources are added: `agent`, `semantic`, `fusion`, `deliverables`, `skills`, `traces`, `domains`. With the existing 17 resources the catalog has 24 resources × 14 actions = 336 policies. ADMIN is allowed every action and cannot be locked out. Every controller endpoint must be explicitly mapped; unknown endpoints fail closed. Existing owner and regional RLS remain in force.

New workspaces: `#/agent`, `#/semantic`, `#/fusion`, `#/deliverables`, `#/skills`, `#/traces`, `#/domains`. Existing metrics, knowledge, reports and audit remain available and link to these workspaces.

## Shared rules

- Lists accept `page/size` and use the shared accessible pagination component. Server-paginated responses are `{items,page,size,total,totalPages}`; legacy arrays remain supported.
- Every execution uses `AuthContext.current()` and records `userId`, `domainCode`, timestamps and safe status/error text. Non-ADMIN users see only their own tasks/runs/deliverables/traces unless an object is explicitly shared.
- Read-only SQL still uses QueryExecutionService/QueryGuard. No controller accepts arbitrary SQL for autonomous tasks. External fusion datasets use an independent AST allow-list, read-only connection, timeout and row cap.
- Human-readable conclusions must cite step IDs, query trace IDs and/or document chunk citations. DEMO and deterministic/local analysis must be labelled; no claim of autonomous real-world action or model reasoning without an actual model response.
- High-risk publishing and outbound delivery require confirmation. `dryRun` or `CONFIG_REQUIRED` never means delivered.
- DEMO seeds are idempotent, preserve human edits and never create outbound network traffic.

## 1. Autonomous Agent and traces

Tables: `agent_task`, `agent_step`.

- `GET/POST /api/agent/tasks`; `GET /api/agent/tasks/{id}`.
- `POST /api/agent/tasks/{id}/execute`; `POST /api/agent/tasks/{id}/retry`.
- `GET /api/agent/tasks/{id}/trace`.
- Create input `{question,domainCode,humanReview}`. Task statuses: DRAFT, READY, RUNNING, WAITING_REVIEW, SUCCEEDED, FAILED. Step types include INTENT, PLAN, SEMANTIC_QUERY, COMPARISON, DRILLDOWN, VALIDATION, CORRECTION, DELIVERY.
- Open sales-decline questions produce a deterministic multi-step plan: current/baseline summary, MoM/YoY, region/channel/category drilldown, anomaly validation, root-cause narrative. Every step is persisted with input/output JSON, SQL, traceId, attempts, duration and safe error.
- SQL failure may retry once with a bounded safe alternative; original and correction steps stay visible. No unlimited retry. Empty results, truncation and inconsistent totals require explicit validation, not fabricated success.
- `GET /api/traces` and `GET /api/traces/{taskId}` provide timeline, evidence and natural-language metric explanations. Replay creates a new task/attempt and never overwrites old evidence.

## 2. Semantic layer

Tables: `semantic_view`.

- `GET/POST /api/semantic/views`; `PUT/DELETE /api/semantic/views/{id}`.
- `POST /api/semantic/compile`; `POST /api/semantic/query`.
- A view binds domainCode, business name, metricCode, approved metric expression, dateColumn and allowed dimensions. Input/output includes version, owner, enabled and natural-language definition.
- Only allow-listed metrics/dimensions can compile. Generated SQL passes the existing QueryGuard and RLS. Compilation returns SQL, dimension, metric definition and assumptions; query returns data plus the same semantic evidence.
- Context follow-ups inherit the session's metric/date/dimension only through explicit stored context, not hidden mutable globals.

## 3. Fusion and RAG

Tables: `fusion_dataset`, `domain_workspace`, `domain_member`, `domain_document`, `rag_chunk`, `rag_session`, `rag_message`.

- `GET /api/fusion/overview`; `GET/POST /api/fusion/datasets`; `DELETE /api/fusion/datasets/{id}`.
- `POST /api/fusion/query` with `{leftDatasetId,rightDatasetId,joinKey,limit}` executes two bounded read-only datasets and an in-memory inner/left join. Duplicate keys, null keys, row caps and join fan-out are reported. No arbitrary remote write or unlimited cartesian product.
- `POST /api/fusion/rag` with `{question,domainCode,sessionId}`; `GET /api/fusion/rag/sessions/{id}`.
- RAG imports UTF-8 text/Markdown through domain document APIs, chunks and indexes locally. Retrieval uses deterministic feature-hashing vectors + cosine and lexical scoring (not an external embedding model), with source document/chunk citations. Optional model generation is never required for a grounded local answer.
- Structured query evidence and document evidence can be returned in one response with separate citations and clear insufficiency when evidence is absent.

## 4. Deep analysis and deliverables

Tables: `deliverable`.

- `GET /api/deliverables`; `POST /api/deliverables` with `{taskId,title,format}`; `GET /api/deliverables/{id}/download`.
- Formats: HTML, MARKDOWN, PPTX, JSON. PPTX is a real Office Open XML presentation generated with Apache POI, not renamed HTML.
- Deliverables contain executive summary, verified findings, dimension contributions, action suggestions, charts/tables, assumptions, SQL/trace citations and document citations where present.
- Forecasts, if requested, are bounded simple trend extrapolations labelled `STATISTICAL_FORECAST`, with actual points and no causal or AI-forecast claim. Root-cause rankings are contribution analysis, not proof of causality.

## 5. Skills, schedules, approval and notifications

Tables: `skill`, `skill_run`, `skill_approval`, `notification_channel`, `notification_delivery`.

- `GET/POST /api/skills`; `PUT/DELETE /api/skills/{id}`; `POST /api/skills/{id}/run`; `POST /api/skills/{id}/publish`; `GET /api/skills/{id}/runs`.
- `GET /api/skills/approvals`; `POST /api/skills/approvals/{id}/approve`; `POST /api/skills/approvals/{id}/reject`.
- `GET/POST /api/skills/notifications`; `POST /api/skills/notifications/{id}/test`.
- Skills contain query/analysis/report definitions, owner/domain, intervalSeconds, enabled/published status and nextRunAt. A scheduled worker uses bounded polling and persisted runs. Manual rerun creates a new run with the triggering user identity.
- Publish creates an approval request unless already approved. Only an authorized approver can publish; edits after approval return to draft.
- DingTalk/Feishu/WeCom use real configured HTTPS webhook calls with timeout and safe errors. EMAIL requires a configured email HTTP gateway; no direct SMTP claim. Missing configuration returns CONFIG_REQUIRED and no network request. Secrets are encrypted and never returned. Test may be dryRun when requested; real delivery records response status without exposing secrets.

## 6. Domain knowledge and isolation

- `GET/POST /api/domains`; `PUT/DELETE /api/domains/{code}`.
- `GET/POST /api/domains/{code}/documents`; `DELETE /api/domains/documents/{id}`.
- `GET /api/domains/{code}/members`; `PUT/DELETE /api/domains/{code}/members/{userId}`.
- Domain code is a bounded identifier. Membership is enforced server-side for documents, retrieval, tasks and runs. ADMIN can manage all domains. Global knowledge is included only when `inheritGlobal=true`; private domain chunks never leak into another domain's retrieval.
- Document create/update chunks atomically replace only that document's index. Deleting a document removes its chunks. Cross-user session ownership is enforced.

## Required proof

- Backend unit/integration tests for planning, correction, validation, semantic allow-list/RLS, fusion join fan-out/security, RAG domain isolation/citations, real PPTX signature/content, scheduler approval, webhook failure/config states and ownership.
- Frontend module/function tests and browser acceptance of all seven workspaces, pagination, task execution, trace evidence, RAG citation, PPT download and approval flows.
- Docs list real capabilities and explicit boundaries: no arbitrary cross-source SQL, no external embedding by default, no hidden autonomous writes, no direct SMTP, no production CM changes and no external delivery without configured endpoints.
