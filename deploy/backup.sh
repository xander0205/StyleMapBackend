#!/bin/sh
# Respaldo de la base de datos (formato custom de pg_dump, comprimido). Uso en el servidor, junto a compose.prod.yaml:
#   ./backup.sh   -> backups/stylemap-AAAAMMDD-HHMMSS.dump
# Programalo a diario (cron), copia la carpeta backups/ fuera del servidor y define tu politica de retencion.
# Restaurar (DESTRUCTIVO: reemplaza los datos actuales; detener antes el backend):
#   docker compose -f compose.prod.yaml exec -T postgres pg_restore -U stylemap -d stylemap --clean --if-exists < backups/ARCHIVO.dump
set -eu
cd "$(dirname "$0")"
mkdir -p backups
file="backups/stylemap-$(date -u +%Y%m%d-%H%M%S).dump"
docker compose -f compose.prod.yaml exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > "$file"
echo "Respaldo: $file ($(du -h "$file" | cut -f1))"
