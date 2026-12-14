# Instrucciones para agentes (Claude Code y otros) — StyleMap Backend

Lee primero `docs/README.md`. Fuente canónica del contexto: `C:\StyleMap\_context` (no versionada).
Ante contradicciones prevalecen el doc 10 (decisiones cerradas) y el doc 05 (privacidad/agenda).

## Reglas no negociables
- Identidad global única del profesional; agendas por `operating_context` (ADR-0003).
- **Nunca** crear exclusión/validación de solapamiento global solo por `professional_id`.
- Un negocio solo ve su propio contexto; nada de agenda independiente ni de otros negocios.
- Autorización en backend por recurso + tenant + sede + contexto; IDs del cliente nunca son confiables.
- Reservas y eventos históricos no se borran: cambian de estado y se auditan.
- Importes `NUMERIC` + ISO 4217; timestamps UTC; reglas en zona IANA de la sede (`America/Bogota` por defecto).
- Secretos solo por variables de entorno. Nada de credenciales en Git ni en logs.
- No hacer `git push`, ni commits con la cuenta corporativa: el responsable hace los commits con su cuenta personal.

## Estructura
`src/main/java/co/stylemap/<modulo>/{domain,application,infrastructure,interfaces}` (ADR-0001). `shared/` es transversal.
Migraciones: `src/main/resources/db/migration/V<n>__<descripcion>.sql`, pequeñas y probadas desde base vacía.

## Comandos (sin JDK 25 local: todo en contenedor)
```powershell
C:\StyleMap\test.ps1 -Only backend      # mvnw verify con Testcontainers en Java 25
docker build -t stylemap-backend:local .
```
Con JDK 25 instalado: `.\mvnw.cmd verify`.

## Definición de terminado
Compila, pruebas relevantes en verde (incluidas negativas de acceso cruzado), migración si cambia datos, OpenAPI actualizado, errores con `code` estable, auditoría cuando aplique, funciona en Docker Compose. No declarar pruebas pasadas si no se ejecutaron.
