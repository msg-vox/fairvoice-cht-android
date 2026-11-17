#!/bin/sh
./render_privacy_policy.py
scp FAIRVOICE_PRIVACY_POLICY.html FAIRVOICE_PRIVACY_POLICY.fr.html FAIRVOICE_PRIVACY_POLICY.hi.html FAIRVOICE_PRIVACY_POLICY.ne.html msg-vox.com:/var/www/MSGVOXWEBSITE/static-site/policies/.
