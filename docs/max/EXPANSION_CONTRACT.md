# Data Agent Max v2 expansion contract

## Dynamic permissions
- `GET /api/permissions/mine` -> `{role,policies:[{resource,action,allowed}],isAdmin}` for current user.
- `GET /api/permissions/catalog` ADMIN -> resources/actions and current role defaults.
- `GET /api/permissions/matrix?role=ANALYST` ADMIN -> same.
- `PUT /api/permissions/{role}/{resource}/{action}` ADMIN body `{allowed:boolean}` -> upsert. ADMIN policies immutable.
- `POST /api/permissions/reset` ADMIN body `{role}` -> restore default policies.
- Resources: overview,chat,sql,metrics,knowledge,dashboards,reports,alerts,datasources,models,users,audit,system,hive,governance,permissions. Actions: view,execute,create,edit,delete,test,activate,evaluate,download,manage,sync,explain,feedback,export.
- Server must enforce every mutation and every resource view; UI only mirrors it. Existing object ownership/RLS remains mandatory.

## CDH6 / Hive
- Extend datasource `dbType=HIVE`, JDBC `jdbc:hive2://host:10000/database`; passwords encrypted. Test real JDBC connection, do not claim CDH live verification without host.
- `GET /api/hive/datasources` -> safe Hive connections.
- `POST /api/hive/datasources/{id}/sync` -> imports databases/tables/columns via JDBC metadata into hive_table_asset; timeouts and identifier validation required.
- `GET /api/hive/tables?datasourceId=&database=&q=` -> table assets; `GET /api/hive/tables/{id}` -> detail.
- `PUT /api/hive/tables/{id}/description` body `{description}` -> human-owned description.
- `POST /api/hive/tables/{id}/interpret` body `{modelId?}` -> `{summary,grain,keys,partitions,joins,qualitySuggestions,usageScenarios,source,model}`. Local deterministic fallback allowed and must be labelled.
- `GET /api/hive/lineage?datasourceId=&table=` -> `{nodes,edges}`; `POST /api/hive/lineage` ANALYST+ permission creates directional edge; `DELETE /api/hive/lineage/{id}`.
- `GET /api/hive/lineage/impact?datasourceId=&database=&table=&direction=UPSTREAM|DOWNSTREAM` -> bounded traversal path, no cycles.
- Include demo CDH-shaped metadata clearly marked DEMO, never as a live cluster.

## Governance
- `GET/POST /api/governance/domains`, `PUT/DELETE /api/governance/domains/{id}`.
- `GET/POST /api/governance/glossary`, `PUT/DELETE /api/governance/glossary/{id}`; q/domain filters.
- `GET/POST /api/governance/quality/rules`, `PUT/DELETE /api/governance/quality/rules/{id}`.
- `POST /api/governance/quality/evaluate` body `{ruleId?}` -> runs safe built-in rule templates only (null ratio, duplicate key, negative amount, freshness, row count) and persists governance_quality_result.
- `GET /api/governance/quality/results?ruleId=&limit=` -> history.
- `GET /api/governance/overview` -> domains/assets/certified terms/rules/pass rate/failing count/stale count.

## Model protocol
- model_config adds `protocol=OPENAI|ANTHROPIC`, `max_tokens`.
- OpenAI: POST `<baseUrl>/chat/completions`, Authorization Bearer, choices[0].message.content.
- Anthropic: POST `<baseUrl>/v1/messages` unless baseUrl already ends `/messages`; headers `x-api-key`, `anthropic-version: 2023-06-01`, Content-Type; body `{model,max_tokens,temperature,system,messages:[{role:'user',content:'...'}]}`; response text from `content[0].text` or content text blocks. Never log Authorization or keys.
- User profiles to configure through encrypted API after implementation: Kimi provider `kimi`, model `k3-pro`, base `https://api.kimi.com/coding/`, protocol `ANTHROPIC`; MiniMax provider `minimax`, model `MiniMax-M4`, base `https://api.minimaxi.com/anthropic`, protocol `ANTHROPIC`. No key in source/docs.
- Existing Moonshot OpenAI remains supported by explicit protocol choice.
- ModelView/ModelRequest expose protocol and maxTokens but never secrets.

## Text-to-SQL quality
- Semantic alias dictionary for revenue/orders/AOV/gross margin/discount/repeat purchase/channel/region/category/month.
- Support month trend, MoM, YoY, TopN, regional/channel/category/customer segmentation, discount, repurchase, target completion, campaign efficiency; reject unsafe/out-of-domain questions with clarification instead of inventing answers.
- Prompt examples selected by lexical relevance, metrics constrained, join cardinality and date semantics documented. One bounded remote correction only.
- Golden tests execute generated SQL on H2 and compare semantic shape/results. Real remote tests reported separately from local gold tests.
