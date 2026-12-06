# Family API deployment

Use `backend` as the Vercel project Root Directory, select the **Other** framework preset, and choose Node.js 22. The Node functions are in `api/`. The Android app continues to use Firebase Authentication. Family profiles, links, invitations, device registrations, trip samples and events live in Neon PostgreSQL.

## Configure the server

Set the following environment variables in Vercel for each environment you deploy.

| Variable | Value |
| --- | --- |
| `DATABASE_URL` | Neon pooled PostgreSQL connection string with TLS enabled. Use a separate database or branch for preview. |
| `FIREBASE_PROJECT_ID` | The Firebase Auth project used by Android, currently `smartaccidentdetectionapp`. |
| `FIREBASE_SERVICE_ACCOUNT_JSON` | Server-side service account JSON for Firebase Cloud Messaging. Use a credential for this project with permission to send FCM messages. |

The Vercel build applies pending SQL files in order under a PostgreSQL transaction lock when `DATABASE_URL` is configured. Running it again skips applied versions. To migrate manually, run `npm ci` and `npm run migrate` in this directory from a trusted server or operator shell with the target database URL supplied through its environment.

`GET /api/health` returns HTTP 200 and `{"status":"ok"}` when the database and current schema are reachable. HTTP 503 means the service needs database configuration, connectivity or migrations. Responses contain no connection information.

## Configure Android

Android defaults to the production origin `https://smart-emergency-accident-detection.vercel.app`. For another environment, set `FAMILY_API_BASE_URL` in your user Gradle properties or build environment and rebuild.

Android sends a Firebase ID token as a Bearer credential to named POST endpoints under `/api/family/`. Each endpoint takes a JSON object. For example, `invite` takes `{}`, `redeem` takes `{"code":"…"}`, and `approve` and `remove-access` take `{"id":"…"}`. Use `trip-update` for telemetry and `trip-end` for a safe arrival. Other endpoints are `account`, `change-link`, `links`, `trip`, `sos`, `overspeed`, and `device`. The earlier `POST /api/family` operation envelope remains supported. Only the HTTPS origin belongs in Android. Keep Neon and service account credentials on the server.

## Operations and rollout

The parent dashboard posts `{"includeTrips":true}` to `/api/family/links` while visible. The response contains the caller's links and a `trips` object keyed by approved driver ID. Each entry includes the latest telemetry and up to ten recent events, including check-ins. Omitting the flag returns only links. The production Vercel functions use Singapore (`sin1`) alongside the Neon database.

| Operation | Behavior |
| --- | --- |
| `finishAccount` | Register or load the verified Firebase user's family profile. Registration preserves an existing role. |
| `createInvite`, `redeemInvite` | A driver shares a ten-minute single-use code. A parent redeems it to create a pending link. |
| `links`, `changeLink` | List the caller's connections, accept or decline a request, set a speed limit, request or approve removal, or remove the link. |
| `telemetry`, `safe_arrival`, `overspeed`, `sos_alert` | Publish the caller's trip updates and events. Discrete events carry a stable UUID for retries. |
| `trip` | An authorized parent reads the driver's latest shared sample and ten recent events. |
| `device` | Associate a Firebase messaging token with the current account for overspeed notifications. |

The migrations initialize Neon. They do not import historical Firestore documents. On a fresh database, users keep their Firebase sign-in and register their family profile again, then reconnect through an invitation. Plan any historical data import before switching existing users.

Run `npm test` for access-policy tests, HTTP checks and the PostgreSQL integration test. After deployment, check health, link two test accounts, confirm trip visibility after driver approval, and confirm access ends after removal. A physical device with a valid FCM registration is needed to verify push delivery.
