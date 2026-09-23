# Fairvoice staging login page contract

Captured from unauthenticated staging responses on 2026-09-23. **This is a partial
contract.** Do not use the unconfirmed provider, phone, code, or success screens
as selectors for login automation. The remaining observations require a staging
test user and a test phone that can receive an SMS.

## Confirmed pages and navigation

| Screen | HTTPS origin and path | Observed contract | Document context |
| --- | --- | --- | --- |
| CHT logged-out page | `https://cht-staging.fairvoice.net/medic/login` | Server-rendered `<form id="form" action="/medic/login" method="POST">`; SSO control is `button#login-sso`. The button has `translate="login.sso"`, whose English translation is “Login with SSO”. The page also has `input#user[name="user"]`, `input#password[name="password"]`, and error paragraphs `.error.offline`, `.error.incorrect`, `.error.unknown`, and `.error.sso_user_invalid`. | Top-level HTML returned by CHT; no iframe in this response. |
| CHT SSO launch | `https://cht-staging.fairvoice.net/medic/login/oidc/authorize` | `/login/script.js` binds `#login-sso` to `requestSSOLogin()`. It makes a GET request to this path, then navigates to the returned Rauthy authorization URL on HTTP 302. | Navigation begins in the CHT top-level document. |
| Rauthy authorization/login | `https://auth.fairvoice.net/auth/v1/oidc/authorize` | The CHT launch produced a 200 HTML response here. Its server-rendered form has `action="/auth/v1/oidc/authorize"`, `method="POST"`, `input[name="email"][type="email"]`, and a `button[name="Login"][type="submit"]`. The email input's `id` was generated and must not be treated as stable. A hidden `template#tpl_auth_providers` contained one provider named `FairVoice SMS`; this establishes availability, **not** the rendered provider button selector. | Top-level HTML response; no iframe in this response. Rauthy sends `frame-ancestors 'none'`, so an iframe integration would need provider support. |
| SMS identity provider host | `https://sms-idp.fairvoice.net` | This HTTPS origin is allowlisted for the Fairvoice OIDC flow in `UrlHandler`. An unauthenticated GET `/login` redirected to Rauthy for the SMS provider's own dashboard; it did **not** expose the end-user SMS phone form. | End-user page context unconfirmed. |

The app currently recognizes `https://cht-staging.fairvoice.net/medic/login/oidc`
as its configured OIDC callback path. That path was found in the app code and
was **not** observed as a successful login redirect in this capture.

## Required observations before step 2 or DOM automation

| Flow point | Information to capture with a real staging login |
| --- | --- |
| Rauthy provider selection | Rendered `FairVoice SMS` control's stable selector or `data-*` hook, its click target, and whether selection navigates the top-level page. The hidden provider template and dynamic email input ID are insufficient selectors. |
| SMS phone form | Exact HTTPS origin, path, frame context, phone input `name` and stable selector, accepted number format, submit control, and validation errors. |
| SMS code form | Exact HTTPS origin, path, frame context, code input `name` and stable selector, submit control, wrong/expired-code errors, and any dynamic rendering. |
| Resend | Control selector, request behavior, wait/cooldown, whether the earlier code is invalidated, and whether the URL or attempt changes. |
| SMS delivery | Sender identity, redacted message template, code length and character set, code expiration, resend behavior, and when an app hash can be appended for SMS Retriever. |
| Successful return | Full redirect chain **without recording tokens or full OIDC URLs**, final CHT origin/path, and a stable rendered logged-in UI marker. Also confirm how a pre-existing session appears. |

Ask the CHT/web and identity-provider owners to provide stable `data-*` hooks for
the provider, phone, code, resend, error, and logged-in states where the current
markup lacks them. If the phone or code form is in a cross-origin iframe, request
a supported top-level flow or provider integration before attempting DOM access.
An end-to-end check on a test device is needed to confirm the SMS sender and
message format. No SMS request was submitted during this capture.

## Capture method and limits

- Read the unauthenticated CHT login HTML and `/login/script.js`, then followed
  the SSO launch response to the Rauthy authorization page using HTTPS requests.
- Inspected Rauthy's returned HTML, including the provider template. The
  provider button is rendered by client JavaScript; its live DOM was not captured.
- No staging test identity or receiving phone was available. No provider
  selection, SMS submission, resend, or successful OIDC return was exercised.
- Only origins, paths, and non-secret DOM attributes are recorded here. OIDC
  state, nonce, code challenge, CSRF values, cookies, phone numbers, and codes
  are intentionally omitted.
