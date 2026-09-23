# Fairvoice staging login page contract

Captured from staging HTTP responses and live browser sessions on 2026-09-23.
**This is still a partial contract.** Selector guarantees, the intermediate
redirect chain, and expired-code behavior remain to be confirmed before login
automation uses them.

## Confirmed pages and navigation

| Screen | HTTPS origin and path | Observed contract | Document context |
| --- | --- | --- | --- |
| CHT logged-out page | `https://cht-staging.fairvoice.net/medic/login` | Server-rendered `<form id="form" action="/medic/login" method="POST">`; SSO control is `button#login-sso`. The button has `translate="login.sso"`, whose English translation is “Login with SSO”. The page also has `input#user[name="user"]`, `input#password[name="password"]`, and error paragraphs `.error.offline`, `.error.incorrect`, `.error.unknown`, and `.error.sso_user_invalid`. | Top-level HTML returned by CHT; no iframe in this response. |
| CHT SSO launch | `https://cht-staging.fairvoice.net/medic/login/oidc/authorize` | `/login/script.js` binds `#login-sso` to `requestSSOLogin()`. It makes a GET request to this path, then navigates to the returned Rauthy authorization URL on HTTP 302. | Navigation begins in the CHT top-level document. |
| Rauthy authorization/login | `https://auth.fairvoice.net/auth/v1/oidc/authorize` | The CHT launch produced a 200 HTML response here. Its server-rendered form has `action="/auth/v1/oidc/authorize"`, `method="POST"`, `input[name="email"][type="email"]`, and a `button[name="Login"][type="submit"]`. The email input's `id` changed between browser visits. After client rendering, the FairVoice SMS control is `button[name="Login: FairVoice SMS"][type="button"]` with `aria-label="Login: FairVoice SMS"`. | Top-level document; no iframe. Rauthy sends `frame-ancestors 'none'`. |
| SMS phone form | `https://sms-idp.fairvoice.net/sms-idp/authorize` | `form[action="/sms-idp/login/start"]` contains `input[name="csrf"][type="hidden"]` and `input[name="identity"][required][autocomplete="tel"]`. The submit button says “Send login code”. The supplied `+44` test number was accepted and advanced to the code form. | Top-level document; no iframe. |
| Phone input that is not a number | `https://sms-idp.fairvoice.net/sms-idp/login/start` | Submitting the literal `invalid` also advanced to the code form without a visible error. This does **not** establish SMS delivery or provider acceptance of that value. The phone form has no `type="tel"`, `pattern`, or `inputmode` constraint in its observed HTML. | Top-level document; no iframe. |
| SMS code form | `https://sms-idp.fairvoice.net/sms-idp/login/start` | `form[action="/sms-idp/login/verify"]` contains `input[name="csrf"][type="hidden"]` and `input[name="otp"][required][autocomplete="one-time-code"][inputmode="numeric"][pattern="[0-9]+"]`. The submit button says “Sign in”. The label says “Six-digit code”. No resend control was present in the initial rendered code form. | Top-level document; no iframe. |
| Wrong code | `https://sms-idp.fairvoice.net/sms-idp/login/verify` | A deliberately incorrect six-digit code returned a page with `p.error` saying “The code was not accepted.” The `input[name="otp"]` and “Sign in” button remained available. No resend control was visible in this returned page. | Top-level document; no iframe. |
| Successful login | `https://cht-staging.fairvoice.net/` | A valid OTP was accepted even after a wrong-code attempt. Fifteen seconds after return, the page had no `#login-sso` and rendered `app-root > div.app-root.bootstrapped.reports` with populated content. The `reports` class reflects the observed landing view; ask the CHT owner for a stable logged-in hook before depending on it. | Top-level document; no iframe. |
| SMS identity provider dashboard login | `https://sms-idp.fairvoice.net/login` | An unauthenticated GET redirected to Rauthy for the provider's own dashboard. This is a separate page from the end-user phone form. | Not part of the tested end-user path. |

The app currently recognizes `https://cht-staging.fairvoice.net/medic/login/oidc`
as its configured OIDC callback path. After a valid OTP, the browser reached
the CHT origin at `/` and rendered the logged-in view above. The intermediate
redirect chain was not recorded, so the callback path is code-derived rather
than directly observed in this capture.

The identity-provider configuration owner reports that the current SMS body is
**only a six-digit code**, with no guaranteed sender number. A code expires
after **five minutes**, and resend has a **one-minute cooldown**. The reported
resend procedure is to navigate back to the phone form and submit it again.
The owner confirms that a new request **invalidates the previous code**. This
invalidation was not independently exercised. The current message does not
contain the app hash required for SMS Retriever; the plan's hands-free capture
requires a sender change.

## Required observations before step 2 or DOM automation

| Flow point | Information to capture with a real staging login |
| --- | --- |
| Selector support | The staging contact believes the observed selectors are stable, but did not confirm an owner-supported contract. Ask the CHT and identity-provider owners to guarantee `#login-sso`, `button[name="Login: FairVoice SMS"]`, `input[name="identity"]`, `input[name="otp"]`, `p.error`, and a logged-in marker, or add `data-*` hooks. |
| SMS phone form | Full accepted-number format, delivery handling for malformed identities, and server-side validation. Both the supplied `+44` test number and literal `invalid` advanced to the code form; this does not prove that arbitrary values can receive an SMS. |
| SMS code form | Expired-code error and any further dynamic rendering. The HTML `pattern` allows other numeric lengths, although the label and current SMS body specify six digits. |
| Resend | No resend control was visible on the initial or wrong-code page. The identity-provider owner says users currently navigate back to the phone form and wait one minute before another request; the new request invalidates the old code. The URL or attempt change was not exercised. |
| SMS delivery | Sender identity, whether delivery failures are reported, and when an app hash can be appended for SMS Retriever. The current body contains only the six-digit code; the owner reports a five-minute code lifetime. |
| Successful return | Intermediate redirect chain **without recording tokens or full OIDC URLs**, owner-supported stable logged-in UI marker, and how a pre-existing session appears. Final CHT origin/path and a rendered logged-in view were observed. |

Ask the CHT/web and identity-provider owners to guarantee the observed
selectors or provide stable `data-*` hooks for the provider, phone, code,
error, and logged-in states. The SMS identity-provider owner can change its
HTML to add hooks if needed. All observed forms were top-level; a future move
into a cross-origin iframe would need a supported top-level flow or provider
integration. A device check is still needed to confirm the SMS sender, which
is not guaranteed by the current configuration.

## Capture method and limits

- Read the unauthenticated CHT login HTML and `/login/script.js`, then followed
  the SSO launch response to the Rauthy authorization page using HTTPS requests.
- Used temporary headless Chromium sessions to click CHT SSO, click FairVoice
  SMS in Rauthy, and submit the supplied staging test number. Inspected the
  live DOM, frame list, and resulting SMS code form. No OTP is stored here.
- A deliberately wrong six-digit code was submitted to capture the returned
  error page. A valid test OTP in the same attempt reached the CHT origin at
  `/` and rendered the populated app view. A separate test submitted the literal
  `invalid` in the phone field and observed that it advanced to the code form.
- Only origins, paths, and non-secret DOM attributes are recorded here. OIDC
  state, nonce, code challenge, CSRF values, cookies, phone numbers, and codes
  are intentionally omitted.
