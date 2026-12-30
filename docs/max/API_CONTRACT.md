# Data Agent Max API contract (implementation source of truth)

Base URL: same origin, `/api`. JSON success envelope: `{ "success": true, "data": ... }`; errors: `{ "success": false, "error": { "code": "...", "message": "...", "traceId": "..." } }`.
Authentication: `POST /api/auth/login` creates an HttpOnly `max_session` cookie and returns CSRF. Browser sends cookie automatically and `X-CSRF-Token` on POST/PUT/PATCH/DELETE. Bearer token is also accepted. All list endpoints return arrays inside `data`, unless noted.

## Authentication and users
- `POST /api/auth/login` body `{username,password}` -> `{user:{id,username,displayName,role,regionScope},csrfToken,expiresAt}`; no authentication required.
- `POST /api/auth/logout` -> `{loggedOut:true}`.
- `GET /api/auth/me` -> `{user,csrfToken}`.
- `GET /api/users` ADMIN -> user array (never password hashes).
- `POST /api/users` ADMIN body `{username,displayName,password,role,regionScope,enabled}` -> user.
- `PUT /api/users/{id}` ADMIN body fields except username optional -> user.
- `DELETE /api/users/{id}` ADMIN, cannot delete current/default admin -> `{deleted:true}`. Implemented as a security-preserving soft delete: disables the account, revokes sessions and retains historical ownership/assets.
- Demo accounts: `admin/Admin@123`, `analyst/Analyst@123`, `viewer/Viewer@123`.

## Overview
- `GET /api/dashboard/summary` -> `{revenue,orders,customers,averageOrderValue,revenueGrowth,orderGrowth,queryCount,activeUsers,regionRows:[{region,revenue,orders}],channelRows:[{channel,revenue}],trendRows:[{month,revenue}],recentAudits:[...]}`.
- `GET /api/system/health` -> `{status,database,uptimeSeconds,javaVersion,orderCount,metricCount,defaultModel,version}`.

## Conversational analysis
- `GET /api/chat/sessions` -> current user's sessions, newest first.
- `POST /api/chat/sessions` body `{title?}` -> session.
- `GET /api/chat/sessions/{id}/messages` -> messages (owner or ADMIN only).
- `POST /api/chat/ask` body `{question,sessionId?,modelId?,execute?:true,humanReview?:false}` -> `{sessionId,messageId,traceId,answer,sql,columns:[string],rows:[[...]],rowCount,totalRows,chart:{type,x,y,title},steps:[{name,status,durationMs,detail}],model:{provider,name,mode},confidence,executionMs,requiresReview?:boolean}`.
- `POST /api/chat/messages/{id}/feedback` body `{feedback:-1|0|1}` -> `{updated:true}`.
- Suggested questions can be frontend constants.

## SQL and saved queries
- `POST /api/sql/execute` ANALYST/ADMIN body `{sql,limit?}` -> same result fields as ask except session/message.
- `POST /api/sql/explain` body `{sql}` -> `{safe,normalizedSql,tables,risks,estimatedRows,plan}`; does not execute.
- `GET /api/sql/snippets` -> own + shared saved queries.
- `POST /api/sql/snippets` body `{name,sql,description?,shared?}` -> saved query.
- `DELETE /api/sql/snippets/{id}` owner/ADMIN -> `{deleted:true}`.

## Semantic layer and knowledge
- `GET /api/metrics` -> metric array `{id,code,name,description,expression,dimensions,unit,owner,enabled}`.
- `POST /api/metrics` ANALYST/ADMIN -> create. `PUT /api/metrics/{id}` update. `DELETE` ADMIN.
- `GET /api/knowledge?q=` -> documents (content included); lexical relevance when q present.
- `POST /api/knowledge` ANALYST/ADMIN `{title,category,content,tags}`.
- `DELETE /api/knowledge/{id}` ADMIN.
- `GET /api/lineage` -> `{nodes:[{id,name,type,columns}],edges:[{source,target,relation}]}`.

## Models and data sources
- `GET /api/models` -> all enabled for normal users, all for ADMIN; secrets never returned. Fields `{id,name,provider,model,baseUrl,enabled,isDefault,default,configured,timeoutSeconds}`.
- `POST /api/models` ADMIN `{name,provider,model,baseUrl,apiKey?,enabled,isDefault,temperature,timeoutSeconds}`.
- `PUT /api/models/{id}` ADMIN same; omitted apiKey retains existing.
- `POST /api/models/{id}/activate` ADMIN -> activated safe model.
- `POST /api/models/{id}/test` ADMIN -> `{success,message,latencyMs}` (no key logging).
- `DELETE /api/models/{id}` ADMIN.
- `GET /api/datasources` ADMIN -> safe list without password.
- `POST /api/datasources` ADMIN -> create `{name,dbType,jdbcUrl,username,password}`.
- `POST /api/datasources/{id}/test` ADMIN -> test result.
- `DELETE /api/datasources/{id}` ADMIN (built-in protected).

## Dashboards, reports, alerts
- `GET /api/dashboards` -> own + shared.
- `POST /api/dashboards` `{name,layoutJson,shared}` -> saved.
- `DELETE /api/dashboards/{id}` owner/ADMIN.
- `GET /api/reports` -> own + ADMIN all.
- `POST /api/reports` ANALYST/ADMIN `{title,format:'HTML'|'MARKDOWN',question}` -> synchronously generates persisted report from real query.
- `GET /api/reports/{id}/download` -> attachment in HTML/Markdown.
- `GET /api/alerts` -> `{rules:[...],events:[...]}`.
- `POST /api/alerts/rules` ANALYST/ADMIN `{name,metricCode,operator,thresholdValue,channel,enabled}`.
- `POST /api/alerts/evaluate` ADMIN -> evaluates all enabled rules against latest daily_metric and stores events.

## Audit, export, feedback
- `GET /api/audit?limit=100&status=&q=` ADMIN -> audits newest first.
- `GET /api/audit/{traceId}` owner/ADMIN -> audit.
- `GET /api/export/query/{traceId}.csv` owner/ADMIN -> CSV of persisted chat result.
- `POST /api/feedback` `{feature,rating,comment}` -> persisted.
- `GET /api/system/demo-stats` -> counts per major table, for data verification UI.

## Authorization matrix
- VIEWER: overview, own chat/sessions/messages, safe generated queries, enabled models, metrics/knowledge/lineage, shared dashboards, own reports, alert read, own trace export/feedback.
- ANALYST: VIEWER + SQL execution/snippets, metric/knowledge/dashboard/report/alert rule editing.
- ADMIN: all + users/models/datasources/audit/all reports/alert evaluation/deletion.
- Region scope `*` means all. Otherwise comma-separated regions; generated queries add a mandatory region predicate and SQL execution adds read-only protection.
