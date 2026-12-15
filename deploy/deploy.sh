#!/usr/bin/env bash
# Despliega o actualiza StyleMap en el servidor. Uso (como el usuario de despliegue, en StyleMapBackend/deploy):
#   ./deploy.sh
# 1) git pull de StyleMapBackend y StyleMapFrontend  2) build y arranque con compose (espera a que todo este sano)
# 3) prueba de humo: /actuator/health por la red interna y https://$DOMAIN  4) programa el respaldo diario (cron).
set -euo pipefail
cd "$(dirname "$0")"
DEPLOY_DIR=$(pwd)
BACKEND_DIR=$(cd .. && pwd)
FRONTEND_DIR=$(cd ../../StyleMapFrontend && pwd)

[ -f .env ] || { echo "Falta deploy/.env (copia .env.prod.example y completa los valores)"; exit 1; }
DOMAIN=$(grep -E '^DOMAIN=' .env | cut -d= -f2-)
[ -n "$DOMAIN" ] || { echo "Define DOMAIN en .env"; exit 1; }

echo "== 1/4 Actualizando codigo"
git -C "$BACKEND_DIR" pull --ff-only
git -C "$FRONTEND_DIR" pull --ff-only
echo "Backend:  $(git -C "$BACKEND_DIR" log -1 --format='%h %s')"
echo "Frontend: $(git -C "$FRONTEND_DIR" log -1 --format='%h %s')"

echo "== 2/4 Construyendo y arrancando (puede tardar varios minutos la primera vez)"
docker compose -f compose.prod.yaml up -d --build --wait --wait-timeout 600
docker image prune -f >/dev/null || true

echo "== 3/4 Prueba de humo"
health=$(docker compose -f compose.prod.yaml exec -T backend sh -c 'wget -qO- http://localhost:${MANAGEMENT_PORT:-8080}/actuator/health' || true)
if printf '%s' "$health" | grep -q '"UP"'; then
  echo "OK  backend /actuator/health (red interna)"
else
  echo "ERROR backend no esta sano. Revisa: docker compose -f compose.prod.yaml logs --tail=200 backend"; exit 1
fi
ok=""
for i in $(seq 1 12); do
  if curl -fsS --max-time 10 "https://$DOMAIN/healthz" >/dev/null && curl -fsS --max-time 10 "https://$DOMAIN/api/v1/system/info" >/dev/null; then
    ok=1; break
  fi
  echo "   esperando HTTPS en https://$DOMAIN ($i/12)..."; sleep 10
done
if [ -n "$ok" ]; then
  echo "OK  https://$DOMAIN responde (web y API)"
else
  echo "ERROR https://$DOMAIN no responde. Revisa DNS (registro A), puertos 80/443 y: docker compose -f compose.prod.yaml logs caddy"; exit 1
fi

echo "== 4/4 Respaldo diario (cron 02:30, retencion en .env)"
chmod +x "$DEPLOY_DIR/backup.sh"
line="30 2 * * * $DEPLOY_DIR/backup.sh >> $DEPLOY_DIR/backups/backup.log 2>&1"
mkdir -p "$DEPLOY_DIR/backups"
( crontab -l 2>/dev/null | grep -v "$DEPLOY_DIR/backup.sh" || true; echo "$line" ) | crontab -
echo "Programado: $line"
echo "Listo. StyleMap corriendo en https://$DOMAIN"
