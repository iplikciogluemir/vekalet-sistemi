#!/usr/bin/env python3
"""
Elasticsearch index template ve Kibana 'Vekalet Takip Paneli' dashboard'unu
otomatik olarak yukler. Harici paket gerektirmez (sadece Python stdlib).

Guvenlik destegi:
  - ELASTICSEARCH_API_KEY veya ELASTICSEARCH_USER + ELASTICSEARCH_PASSWORD
  - KIBANA_USER + KIBANA_PASSWORD (tanimli degilse ELASTICSEARCH_* kullanilir)
  - CA_CERT_PATH ile ozel TLS CA dogrulamasi (production HTTPS ortamlari icin)
"""

import base64
import json
import os
import ssl
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ES_URL = os.environ.get("ELASTICSEARCH_URL", "http://localhost:9200").rstrip("/")
KIBANA_URL = os.environ.get("KIBANA_URL", "http://localhost:5601").rstrip("/")
ES_API_KEY = os.environ.get("ELASTICSEARCH_API_KEY", "").strip()
ES_USER = os.environ.get("ELASTICSEARCH_USER", "").strip()
ES_PASSWORD = os.environ.get("ELASTICSEARCH_PASSWORD", "")
KIBANA_USER = os.environ.get("KIBANA_USER", ES_USER).strip()
KIBANA_PASSWORD = os.environ.get("KIBANA_PASSWORD", ES_PASSWORD)
CA_CERT_PATH = os.environ.get("CA_CERT_PATH", "").strip()

ROOT_DIR = Path(__file__).resolve().parent.parent
TEMPLATE_PATH = ROOT_DIR / "elk" / "elasticsearch" / "index-template.json"
DASHBOARD_PATH = ROOT_DIR / "elk" / "kibana" / "vekalet-takip-paneli.ndjson"


def build_ssl_context() -> ssl.SSLContext | None:
    if CA_CERT_PATH:
        return ssl.create_default_context(cafile=CA_CERT_PATH)
    return None


def auth_headers(api_key: str, user: str, password: str) -> dict[str, str]:
    if api_key:
        return {"Authorization": f"ApiKey {api_key}"}
    if user and password:
        raw = base64.b64encode(f"{user}:{password}".encode("utf-8")).decode("ascii")
        return {"Authorization": f"Basic {raw}"}
    return {}


def wait_for(url: str, label: str, headers: dict[str, str], ctx: ssl.SSLContext | None, timeout_sec: int = 180) -> None:
    deadline = time.time() + timeout_sec
    while time.time() < deadline:
        try:
            req = urllib.request.Request(url, headers=headers)
            with urllib.request.urlopen(req, timeout=5, context=ctx) as resp:
                if 200 <= resp.status < 300:
                    print(f"[OK] {label} hazir: {url}")
                    return
        except Exception:
            pass
        print(f"[BEKLENIYOR] {label} henuz hazir degil, tekrar deneniyor...")
        time.sleep(3)
    print(f"[HATA] {label} zaman asimina ugradi: {url}", file=sys.stderr)
    sys.exit(1)


def apply_index_template(headers: dict[str, str], ctx: ssl.SSLContext | None) -> None:
    data = TEMPLATE_PATH.read_bytes()
    req_headers = {"Content-Type": "application/json", **headers}
    req = urllib.request.Request(
        f"{ES_URL}/_index_template/vekalet-logs-template",
        data=data,
        method="PUT",
        headers=req_headers,
    )
    with urllib.request.urlopen(req, timeout=15, context=ctx) as resp:
        body = resp.read().decode("utf-8")
        print(f"[OK] Elasticsearch index template yuklendi ({resp.status}): {body}")


def import_kibana_dashboard(headers: dict[str, str], ctx: ssl.SSLContext | None) -> None:
    boundary = "----VekaletKibanaBoundary987654"
    ndjson_bytes = DASHBOARD_PATH.read_bytes()
    payload = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="vekalet-takip-paneli.ndjson"\r\n'
        f"Content-Type: application/ndjson\r\n\r\n"
    ).encode("utf-8") + ndjson_bytes + f"\r\n--{boundary}--\r\n".encode("utf-8")

    req_headers = {
        "kbn-xsrf": "true",
        "Content-Type": f"multipart/form-data; boundary={boundary}",
        **headers,
    }
    req = urllib.request.Request(
        f"{KIBANA_URL}/api/saved_objects/_import?overwrite=true",
        data=payload,
        method="POST",
        headers=req_headers,
    )
    with urllib.request.urlopen(req, timeout=30, context=ctx) as resp:
        result = json.loads(resp.read().decode("utf-8"))
        if not result.get("success", False):
            print(f"[HATA] Kibana import basarisiz: {result}", file=sys.stderr)
            sys.exit(1)
        print(f"[OK] Kibana 'Vekalet Takip Paneli' yuklendi (obje sayisi: {result.get('successCount')})")
        print(f"     Panel URL: {KIBANA_URL}/app/dashboards#/view/vekalet-takip")


def main() -> None:
    ctx = build_ssl_context()
    es_headers = auth_headers(ES_API_KEY, ES_USER, ES_PASSWORD)
    kb_headers = auth_headers("", KIBANA_USER, KIBANA_PASSWORD)

    wait_for(f"{ES_URL}/_cluster/health", "Elasticsearch", es_headers, ctx)
    apply_index_template(es_headers, ctx)
    wait_for(f"{KIBANA_URL}/api/status", "Kibana", kb_headers, ctx)
    import_kibana_dashboard(kb_headers, ctx)


if __name__ == "__main__":
    main()
