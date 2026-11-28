#!/bin/bash
# Runs on the Tokyo server as root: installs /tmp/ldrelay as /opt/ldrelay/ldrelay and (re)starts it.
# /etc/ldrelay.env is built from ~/lingdaily/.env on first install; keys never leave the server.
set -euo pipefail
install -d -m 755 /opt/ldrelay
install -m 755 /tmp/ldrelay /opt/ldrelay/ldrelay
if [ ! -f /etc/ldrelay.env ]; then
  get() { grep -E "^$1=" ~/lingdaily/.env | head -1 | cut -d= -f2- | tr -d "\"'"; }
  umask 077
  {
    echo "RELAY_LISTEN=127.0.0.1:8090"
    echo "GEMINI_API_KEY=$(get GEMINI_API_KEY)"
    echo "OPENAI_API_KEY=$(get OPENAI_API_KEY)"
    echo "SUPABASE_URL=$(get NEXT_PUBLIC_SUPABASE_URL)"
    echo "SUPABASE_SERVICE_ROLE_KEY=$(get SUPABASE_SERVICE_ROLE_KEY)"
  } > /etc/ldrelay.env
fi
install -m 644 /tmp/ldrelay.service /etc/systemd/system/ldrelay.service
systemctl daemon-reload
systemctl enable ldrelay >/dev/null 2>&1
systemctl restart ldrelay
sleep 1
systemctl is-active ldrelay
