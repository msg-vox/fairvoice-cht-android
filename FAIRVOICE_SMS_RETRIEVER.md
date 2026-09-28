# Fairvoice SMS Retriever sender contract

The Android receiver accepts one UTF-8 message in this exact format, with the
hash calculated from `org.medicmobile.webapp.mobile.fairvoice` and the signing
certificate of the installed app:

```text
Fairvoice login code: 123456
AbCdEfGh+12
```

The code is six ASCII digits. Replace the example hash with the real 11-character
hash. The complete message must be at most 140 bytes. Send the code and hash in
the SMS itself; keep issuing and validating codes on the identity-provider
server. The current staging sender sends only the code, so automatic retrieval
cannot work until its template is deployed. The web code form remains usable.

Calculate hashes separately for each actual signing certificate. For a keystore,
export its public certificate to a temporary DER file, then run the helper:

```sh
keytool -exportcert -keystore PATH_TO_KEYSTORE -alias SIGNING_ALIAS -file /tmp/fairvoice-cert.der
python3 scripts/fairvoice_sms_hash.py /tmp/fairvoice-cert.der
rm /tmp/fairvoice-cert.der
```

For a Play-signed production app, download the **app signing certificate** DER
from Play Console and pass it directly to the helper. The upload certificate can
differ from the certificate on users' devices. Confirm each hash by inspecting
the signing certificate of an installed staging or production build and sending
a test SMS to that build. Do not put keystore passwords or private keys in this
repository.

The local debug keystore generated in this workspace produced `QPPZ3UYMOcf`.
That value was verified with an independent SHA-256/Base64 calculation and only
applies to builds signed by that exact local certificate. The production app
signing certificate is not available here, so its hash remains to be calculated
and verified before the production sender template is enabled.
