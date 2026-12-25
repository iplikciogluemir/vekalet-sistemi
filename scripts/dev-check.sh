#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"

echo "1) Hos geldin API testi..."
curl -sf "$BASE_URL/api/welcome" | python3 -m json.tool

echo ""
echo "2) TEAM_LEAD (tl) girisi..."
TL_TOKEN=$(curl -sf -X POST "$BASE_URL/api/auth/login" \
  -H 'Content-Type: application/json' \
  -d '{"username":"tl","password":"Demo1234!"}' \
  | python3 -c "import sys,json; print(json.load(sys.stdin)['token'])")
echo "   TL JWT alindi."

echo ""
echo "3) PO (po) girisi..."
PO_RESP=$(curl -sf -X POST "$BASE_URL/api/auth/login" \
  -H 'Content-Type: application/json' \
  -d '{"username":"po","password":"Demo1234!"}')
PO_TOKEN=$(echo "$PO_RESP" | python3 -c "import sys,json; print(json.load(sys.stdin)['token'])")
PO_ID=$(echo "$PO_RESP" | python3 -c "import sys,json; print(json.load(sys.stdin)['user']['id'])")
echo "   PO JWT alindi (userId=$PO_ID)."

echo ""
echo "4) Neo4j dinamik yetki kontrolu (PO icin)..."
curl -sf "$BASE_URL/api/delegations/check?userId=$PO_ID" \
  -H "Authorization: Bearer $PO_TOKEN" | python3 -m json.tool

echo ""
echo "5) Korumali islem testi (PO vekalet yetkisi ile)..."
curl -sf -X POST "$BASE_URL/api/delegations/protected-action" \
  -H "Authorization: Bearer $PO_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"actionName":"PROD_RELEASE_APPROVAL","targetResource":"core-service v1.0"}' | python3 -m json.tool

echo ""
echo "[TAMAM] Tum smoke testler basariyla gecti!"
