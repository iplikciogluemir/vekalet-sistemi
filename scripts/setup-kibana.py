#!/usr/bin/env python3
"""
Elasticsearch index template ve Kibana 'Vekalet Takip Paneli' dashboard'unu
otomatik olarak yukler. Harici paket gerektirmez (sadece Python stdlib).
"""

import json
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ES_URL = os.environ.get("ELASTICSEARCH_URL", "http://localhost:9200").rstrip("/")
KIBANA_URL = os.environ.get("KIBANA_URL", "http://localhost:5601").rstrip("/")
ROOT_DIR = Path(__file__).resolve().parent.parent
TEMPLATE_PATH = ROOT_DIR / "elk" / "elasticsearch" / "index-template.json"
DASHBOARD_PATH = ROOT_DIR / "elk" / "kibana" / "vekalet-takip-paneli.ndjson"


def wait_for(url: str, label: str, timeout_sec: int = 180) -> None:
    deadline = time.time() + timeout_sec
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(url, timeout=5) as resp:
                if 200 <= resp.status < 300:
                    print(f"[OK] {label} hazir: {url}")
                    return
        except Exception:
            pass
        print(f"[BEKLENIYOR] {label} henuz hazir degil, tekrar deneniyor...")
        time.sleep(3)
    print(f"[HATA] {label} zaman asimina ugradi: {url}", file=sys.stderr)
    sys.exit(1)


def apply_index_template() -> None:
    data = TEMPLATE_PATH.read_bytes()
    req = urllib.request.Request(
        f"{ES_URL}/_index_template/vekalet-logs-template",
        data=data,
        method="PUT",
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        body = resp.read().decode("utf-8")
        print(f"[OK] Elasticsearch index template yuklendi ({resp.status}): {body}")


def import_kibana_dashboard() -> None:
    boundary = "----VekaletKibanaBoundary987654"
    ndjson_bytes = DASHBOARD_PATH.read_bytes()
    payload = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="vekalet-takip-paneli.ndjson"\r\n'
        f"Content-Type: application/ndjson\r\n\r\n"
    ).encode("utf-8") + ndjson_bytes + f"\r\n--{boundary}--\r\n".encode("utf-8")

    req = urllib.request.Request(
        f"{KIBANA_URL}/api/saved_objects/_import?overwrite=true",
        data=payload,
        method="POST",
        headers={
            "kbn-xsrf": "true",
            "Content-Type": f"multipart/form-data; boundary={boundary}",
        },
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        result = json.loads(resp.read().decode("utf-8"))
        if not result.get("success", False):
            print(f"[HATA] Kibana import basarisiz: {result}", file=sys.stderr)
            sys.exit(1)
        print(f"[OK] Kibana 'Vekalet Takip Paneli' yuklendi (obje sayisi: {result.get('successCount')})")
        print(f"     Panel URL: {KIBANA_URL}/app/dashboards#/view/vekalet-takip")


def main() -> None:
    wait_for(f"{ES_URL}/_cluster/health", "Elasticsearch")
    apply_index_template()
    wait_for(f"{KIBANA_URL}/api/status", "Kibana")
    import_kibana_dashboard()


if __name__ == "__main__":
    main()
