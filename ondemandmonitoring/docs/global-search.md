# Global Search

The feature is opt-in. The browser checks GET /api/search/enabled after sign-in.
POST /api/search/query accepts a JSON object such as
`{"query":"duong d1","types":["ORDER"],"limit":4}`.
The response uses the standard data envelope with groups of items and hasMore.
Two normalized characters use prefix matching. Longer terms can also match substrings.
Results are private to the current account. Do not log request bodies or cache responses.

| Role | Results |
| --- | --- |
| CUSTOMER | Own orders, missions via own order reports, active services |
| MANAGER | Managed orders, missions, active services |
| STAFF | Assigned missions in the same scope as the staff list, including historical assignments |
| ADMIN | Accounts with masked email, services including inactive entries |

## Rollout

1. Use a PostgreSQL UTF8 copy. Inspect existing indexes and run src/main/resources/seeddata/migrations/global_search_indexes.sql via psql with ON_ERROR_STOP outside a transaction. Check for invalid indexes with the query below. If pg_trgm is unavailable, omit the extension and GIN statements and set APP_GLOBAL_SEARCH_CONTAINS=false for prefix-only lookup.
2. Set APP_GLOBAL_SEARCH_ROLES to a comma-separated subset of CUSTOMER,MANAGER,STAFF,ADMIN and APP_GLOBAL_SEARCH_TYPES to a subset of ORDER,MISSION,SERVICE,ACCOUNT. Defaults include all. These settings only restrict visibility. Enable APP_GLOBAL_SEARCH_ENABLED=true and restart the backend.
3. Start or build the frontend with VITE_GLOBAL_SEARCH=true. Verify every enabled role, local filters, and forbidden direct links. Monitor query latency, connection pool usage, 429 and 5xx responses. The fixed window is 120 queries per minute per account per application instance.
4. To disable, turn off APP_GLOBAL_SEARCH_ENABLED and restart, then disable VITE_GLOBAL_SEARCH and reload clients. Staff gets the original header filter back. To remove search indexes only, run rollback_global_search_indexes.sql outside a transaction. The shared extension remains.

```sql
SELECT c.relname, i.indisvalid
FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
WHERE left(c.relname, 3) = 'gs_';
```

## Local verification

Run GlobalSearchServiceTest and the order and mission authorization suites. In the frontend run Vitest on GlobalSearch.test and OperatorLayout.test. With the UI on http://127.0.0.1:5173 and an isolated backend, run node e2e/live/global-search.live.mjs. Supply GS_FIXTURES as a private temporary file with one space-separated role, user ID and valid test access token per line. Use the customer who owns GS_MISSION and the staff member assigned to it first. GS_ORDER and GS_SHOTS are optional. The live script assumes the local demo service and admin search term. Never commit the file or screenshots. Run only against a disposable DB copy.
