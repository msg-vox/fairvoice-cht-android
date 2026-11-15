# Simplify Fairvoice login in committed steps

## Summary

Change the login journey from **choose method → phone picker → confirm number → redirects → SMS verification** to **enter or select number → Send code → automatic verification or enter code → app**.

Implement the following steps in order. Include relevant tests in each change, verify it, then commit with `jj commit -m "<message>"`. Each commit should leave the app working independently.

## Implementation and commit sequence

1. **Refactor login coordination while preserving current behavior.**
   - Replace overlapping login-mode flags with one explicit mode: phone login, user-controlled provider login, or configured manual login.
   - Keep authentication progress separate from presentation.
   - Extract WebView page detection and JavaScript actions into a small adapter.
   - Make SMS retrieval report outcomes to the coordinator; keep recovery decisions and timers in the coordinator.
   - Preserve attempt/navigation identifiers and duplicate-submission protection.
   - **Benefit:** establishes clearer responsibilities before changing the user experience.
   - **Validation:** existing coordinator, routing, SMS, and WebView tests pass; add matching tests for extracted classes.
   - **Commit:** `jj commit -m "refactor: centralize Fairvoice login coordination"`

2. **Introduce one phone-first login screen.**
   - Replace the automatic/manual choice and number dialog with country, phone number, and **Send code** on one screen.
   - Add an optional **Use this phone’s number** action that fills the form without submitting it.
   - Keep **Use manual login** and the privacy policy accessible.
   - Show routing loading/retry status on this screen; enable submission only after routing validation.
   - Keep Fairvoice presentation changes in its flavor resources.
   - **Benefit:** removes the initial choice and mandatory phone-picker interruption.
   - **Validation:** test typed entry, suggested numbers, cancelled suggestions, missing Google Play services, and routing failure/retry.
   - **Commit:** `jj commit -m "feat: make phone entry the first Fairvoice login screen"`

3. **Remove repeated number confirmation.**
   - Update the displayed country as a valid international number is entered.
   - Treat **Send code** as the single explicit confirmation.
   - Show invalid or unsupported numbers inline; remove the extra confirmation after a country correction.
   - **Benefit:** reduces taps and makes number corrections easier.
   - **Validation:** test national/international formats, country changes, invalid numbers, unsupported routes, and repeated submission taps.
   - **Commit:** `jj commit -m "fix: require only one Fairvoice phone confirmation"`

4. **Keep recovery within the selected login flow.**
   - When SMS retrieval is unavailable or expires, keep the selected provider’s code form available for typing.
   - Reveal provider verification errors so users can correct their code.
   - If automation fails on a usable provider page, stop automation and expose that page.
   - For navigation failures, show a persistent error with **Try again** and **Use manual login**. Retry returns to phone entry and requires explicit submission.
   - Navigate to the configured manual server only after an explicit manual-login choice.
   - **Benefit:** avoids restarting login or switching servers when automatic assistance fails.
   - **Validation:** test retrieval failure/timeout, wrong codes, missing page elements, navigation failures, late callbacks, and successful completion after manual code entry.
   - **Commit:** `jj commit -m "fix: preserve Fairvoice SMS login during recovery"`

5. **Complete journey-level regression coverage.**
   - Extend Fairvoice WebView instrumentation coverage for the revised journey.
   - Check rotation, interrupted login, reset, saved-session reopening, and retained-provider-session account protection.
   - Run `make test flavor=Fairvoice`, `make test flavor=Unbranded`, and Fairvoice instrumentation tests.
   - Validate on devices with working SMS retrieval and without Google Play services before publishing.
   - **Benefit:** verifies the complete experience and protects shared Android behavior.
   - **Commit:** `jj commit -m "test: cover simplified Fairvoice login journeys"`

## Acceptance criteria

- A supported user can request a code from one phone-entry screen without choosing “automatic login.”
- Failed SMS retrieval permits code entry without changing servers.
- Completed sessions retain immediate/offline reopening.
- Reset preserves offline databases.
- Each logical change has its own verified Jujutsu commit, using the Conventional Commit prefixes shown above.

## Assumptions and boundaries

- Android changes only; existing CHT/provider redirects and SMS format remain.
- No public JavaScript bridge or routing-schema changes.
- Preserve online routing validation, origin restrictions, and account-switch protections.
- Do not add persistent phone-number storage.
- No issue number was supplied; if one is assigned, use its scope consistently, such as `feat(#1234): …`.
- This assessment is based on source and existing tests; live login validation remains part of implementation.
