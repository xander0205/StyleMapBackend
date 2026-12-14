#!/bin/sh
# Respaldo de la base de datos (formato custom de pg_dump, comprimido). Uso en el servidor, junto a compose.prod.yaml:
#   ./backup.sh   -> backups/stylemap-AAAAMMDD-HHMMSS.dump
# deploy.sh lo programa a diario con cron (02:30, hora del servidor). Retencion: BACKUP_RETENTION_DAYS (14 por defecto).
# Copia fuera del servidor (opcional): define BACKUP_REMOTE en .env con un destino de rclone (p. ej. oci:stylemap-backups)
# y configura rclone una vez con `rclone config`.
# Restaurar (DESTRUCTIVO: reemplaza los datos actuales; detener antes el backend). Ver docs/despliegue-preproductivo.md:
#   docker compose -f compose.prod.yaml stop backend
#   docker compose -f compose.prod.yaml exec -T postgres pg_restore -U stylemap -d stylemap --clean --if-exists < backups/ARCHIVO.dump
#   docker compose -f compose.prod.yaml start backend
set -eu
cd "$(dirname "$0")"
RETENTION_DAYS=$(grep -E '^BACKUP_RETENTION_DAYS=' .env 2>/dev/null | cut -d= -f2- || true)
REMOTE=$(grep -E '^BACKUP_REMOTE=' .env 2>/dev/null | cut -d= -f2- || true)
RETENTION_DAYS=${RETENTION_DAYS:-14}
mkdir -p backups
file="backups/stylemap-$(date -u +%Y%m%d-%H%M%S).dump"
docker compose -f compose.prod.yaml exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > "$file.tmp"
mv "$file.tmp" "$file"
echo "$(date -u +%FT%TZ) Respaldo: $file ($(du -h "$file" | cut -f1))"
# Retencion local
find backups -name 'stylemap-*.dump' -type f -mtime +"$RETENTION_DAYS" -print -delete
# Copia fuera del servidor (opcional)
if [ -n "$REMOTE" ]; then
  if command -v rclone >/dev/null 2>&1; then
    rclone copy "$file" "$REMOTE" && echo "Copiado a $REMOTE"
    rclone delete "$REMOTE" --min-age "${RETENTION_DAYS}d" --include 'stylemap-*.dump' || true
  else
    echo "AVISO: BACKUP_REMOTE definido pero rclone no esta instalado (sudo apt-get install -y rclone)" >&2
  fi
fi
