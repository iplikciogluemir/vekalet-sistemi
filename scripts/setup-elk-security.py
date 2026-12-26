#!/usr/bin/env python3
"""
Idempotently configures Elasticsearch 8 production security accounts over HTTPS:
  1) Sets the built-in `kibana_system` password to KIBANA_SYSTEM_PASSWORD.
  2) Creates/updates the least-privilege `vekalet_logstash_writer` role.
  3) Creates/updates the `LOGSTASH_ES_USER` account with LOGSTASH_ES_PASSWORD.
"""

import base64
import json
import os
import ssl
import sys
import time
import urllib.error
import urllib.request

ES_URL = os.environ.get("ELASTICSEARCH_URL", "https://elasticsearch:9200").rstrip("/")
ELASTIC_PASSWORD = os.environ["ELASTIC_PASSWORD"]
KIBANA_SYSTEM_PASSWORD = os.environ["KIBANA_SYSTEM_PASSWORD"]
LOGSTASH_ES_USER = os.environ.get("LOGSTASH_ES_USER", "logstash_writer")
LOGSTASH_ES_PASSWORD = os.environ["LOGSTASH_ES_PASSWORD"]
CA_CERT_PATH = os.environ.get("CA_CERT_PATH", "/certs/ca/ca.crt")

SSL_CTX = ssl.create_default_context(cafile=CA_CERT_PATH) if (CA_CERT_PATH and os.path.exists(CA_CERT_PATH)) else None


def auth_header(user: str, password: str) -> str:
    token = base64.b64encode(f"{user}:{password}".encode("utf-8")).decode("ascii")
    return f"Basic {token}"


def es_request(method: str, path: str, payload: dict | None = None) -> tuple[int, str]:
    body = json.dumps(payload).encode("utf-8") if payload is not None else None
    req = urllib.request.Request(
        f"{ES_URL}{path}",
        data=body,
        method=method,
        headers={
            "Authorization": auth_header("elastic", ELASTIC_PASSWORD),
            "Content-Type": "application/json",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=15, context=SSL_CTX) as resp:
            return resp.status, resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as err:
        return err.code, err.read().decode("utf-8", errors="replace")


def wait_for_elasticsearch() -> None:
    for attempt in range(1, 46):
        try:
            status, _ = es_request("GET", "/_cluster/health")
            if status == 200:
                print(f"[elk-users-init] Elasticsearch HTTPS ready (attempt {attempt}).")
                return
        except Exception as exc:
            print(f"[elk-users-init] Waiting for Elasticsearch ({attempt}/45): {exc}")
        time.sleep(2)
    print("[elk-users-init] ERROR: Elasticsearch did not become reachable.", file=sys.stderr)
    sys.exit(1)


def main() -> None:
    wait_for_elasticsearch()

    # 1. Set kibana_system password
    status, body = es_request(
        "POST",
        "/_security/user/kibana_system/_password",
        {"password": KIBANA_SYSTEM_PASSWORD},
    )
    if status != 200:
        print(f"[elk-users-init] Failed to set kibana_system password: {status} {body}", file=sys.stderr)
        sys.exit(1)
    print("[elk-users-init] Configured kibana_system password.")

    # 2. Create least-privilege role for Logstash writer
    status, body = es_request(
        "POST",
        "/_security/role/vekalet_logstash_writer",
        {
            "cluster": ["monitor", "manage_index_templates"],
            "indices": [
                {
                    "names": ["vekalet-logs-*"],
                    "privileges": ["create_doc", "create_index", "auto_configure", "write"],
                }
            ],
        },
    )
    if status not in (200, 201):
        print(f"[elk-users-init] Failed to create role vekalet_logstash_writer: {status} {body}", file=sys.stderr)
        sys.exit(1)
    print("[elk-users-init] Configured role vekalet_logstash_writer.")

    # 3. Create or update logstash_writer user
    status, body = es_request(
        "POST",
        f"/_security/user/{LOGSTASH_ES_USER}",
        {
            "password": LOGSTASH_ES_PASSWORD,
            "roles": ["vekalet_logstash_writer"],
            "full_name": "Vekalet Logstash Pipeline Writer",
        },
    )
    if status not in (200, 201):
        print(f"[elk-users-init] Failed to configure user {LOGSTASH_ES_USER}: {status} {body}", file=sys.stderr)
        sys.exit(1)
    print(f"[elk-users-init] Configured least-privilege user '{LOGSTASH_ES_USER}'.")


if __name__ == "__main__":
    main()
