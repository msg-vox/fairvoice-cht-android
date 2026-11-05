#!/bin/sh
./render_privacy_policy.py
scp FAIRVOICE_PRIVACY_POLICY.html msg-vox.com:/var/www/MSGVOXWEBSITE/static-site/policies/.
