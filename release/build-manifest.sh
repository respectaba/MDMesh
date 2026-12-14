#!/usr/bin/env sh
# Emits manifest.json — the signed fleet-update contract.
# Args: VERSION CHANNEL SERVER_IMG WEB_IMG APK_FILE APK_VERSIONCODE APK_CHECKSUM PROTO_VERSION [SERVER_DIGEST WEB_DIGEST]
# SERVER_DIGEST / WEB_DIGEST (sha256:<64 hex>, the pushed images' registry digests) are signed with the rest, and the
# updater refuses a pulled image whose digest differs, so re-pointing a tag after the release cannot swap what runs.
set -eu
python3 - "$@" <<'PY'
import sys, json, hashlib
import re
ver, ch, server_img, web_img, apk, apk_vc, apk_ck, proto = sys.argv[1:9]
digests = sys.argv[9:11]
if len(digests) not in (0, 2):
    sys.exit("give both SERVER_DIGEST and WEB_DIGEST, or neither")
for d in digests:
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", d):
        sys.exit("not an image digest (sha256:<64 hex>): %r" % d)
sha = hashlib.sha256(open(apk, "rb").read()).hexdigest()
m = {
  "version": ver, "channel": ch,
  "components": {
    "serverImage": server_img, "webImage": web_img,
    **({"serverImageDigest": digests[0], "webImageDigest": digests[1]} if digests else {}),
    "apk": {"file": apk.split("/")[-1], "versionCode": int(apk_vc),
            "sha256": sha, "signatureChecksum": apk_ck},
  },
  "compat": {"minAgentProtocol": "1.0", "maxAgentProtocol": proto},
}
open("manifest.json", "w").write(json.dumps(m, indent=2) + "\n")
print("wrote manifest.json")
PY
