#!/usr/bin/env python3
"""Print the SMS Retriever hash for a Fairvoice signing certificate in DER format."""

import base64
import hashlib
import sys
from pathlib import Path


PACKAGE = "org.medicmobile.webapp.mobile.fairvoice"


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit("Usage: fairvoice_sms_hash.py SIGNING_CERT.der")
    certificate = Path(sys.argv[1]).read_bytes()
    if not certificate:
        raise SystemExit("Signing certificate is empty")
    payload = (PACKAGE + " " + certificate.hex()).encode("ascii")
    print(base64.b64encode(hashlib.sha256(payload).digest()).decode("ascii")[:11])


if __name__ == "__main__":
    main()
