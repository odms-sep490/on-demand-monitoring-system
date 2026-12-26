# Account settings

## Deployment sequence

1. Back up PostgreSQL. Apply `src/main/resources/seeddata/migrations/add_account_settings.sql` once per environment before starting the new BE. It is safe to repeat. Keep `ddl-auto` on the environment's non-destructive setting. Do not reset the database. The existing `object_cleanup_outbox` schema and worker are required.
2. Confirm the application's S3 principal has GetObject, PutObject and DeleteObject only as needed on `users/avatars/*`. Keep objects private. Use the environment's existing AWS_REGION and AWS_S3_BUCKET. Keep AWS_S3_ROOT_PREFIX empty outside isolated tests. Keep the cleanup worker enabled and monitor USER_AVATAR tasks in DEAD. The worker deletes current objects. Versioned buckets may retain noncurrent versions according to bucket policy.
3. GlobalSignOut needs aws.cognito.signin.user.admin. For a different linked subject or missing self-service scope, verify cognito-idp:AdminUserGlobalSignOut on the specific pool for the **Cognito client principal**. Do not grant Cognito access to the S3 user by default. A providerConfirmed=false response means global revocation is unconfirmed and other sessions may still refresh. Retry from a fresh authenticated session after resolving the provider failure. Never queue bearer tokens.
4. Configure APP_WS_ALLOWED_ORIGINS for the exact web origins if different from the local defaults. APP_WS_EXPIRY_CHECK_MS defaults to 15000 for closing expired sockets. Check that the web CSP permits the bucket HTTPS host and blob previews. Deploy BE before FE. JWT validation is local. Previously issued tokens can remain usable until expiration, including tokens blocked by an earlier deployment. Retire the previous deployment after its outstanding tokens expire.
5. Verify logged-in avatar replacement, current-session logout, global logout, fresh login and worker results on test accounts before rollout. Browser and provider SSO cookies outside ODMS are not managed by this API.

## Rollback

Roll back the FE first. Maintain the USER_AVATAR guard until pending tasks have drained. Disable new avatar writes at the gateway if necessary. Never drop the new columns or delete referenced keys. Pre-feature logout calls the global provider API, so avoid reverting that behavior inadvertently.

## Isolated E2E

Use a local **disposable copy** named as20_copy_<digits> on a dedicated port other than 5433. Apply the migration. Require no pending or processing cleanup tasks and one active linked fixture per role without a photo. The integration server imports only the account endpoints and uses synthetic JWTs and a mock Cognito provider. AWS S3 and PostgreSQL are real.

Set AS20_URL to jdbc:postgresql://127.0.0.1:<port>/as20_copy_<digits>, AS20_RUN to a fresh as20_<lowercase letters or digits>, SPRING_DATASOURCE_USERNAME, SPRING_DATASOURCE_PASSWORD and AWS credentials for Dev only. Set SPRING_AI_OPENAI_API_KEY to a dummy fixture value for auto-configuration. Run `mvnw.cmd test -Dtest=AccountSettingsDevHarness`. The server listens on 127.0.0.1:18241, creates a temporary fixture directory starting with AS20_RUN in TEMP and writes short-lived synthetic tokens to its fixtures file. Do not publish that file. Set AS20_FIXTURES to that directory in the FE shell, optionally set PW_CHROMIUM_PATH and run `npx playwright test --config playwright.account.config.ts`. Create an empty file named done in AS20_FIXTURES when the test finishes. Verify the BE assertions, cleanup statuses and empty Dev prefix before destroying the copy. Do not point this suite at production.
