# StyleMap — Workspace local

`C:\StyleMap` orquesta dos repositorios independientes y **no es un repositorio Git**.

```
C:\StyleMap
├── _context\            documentación canónica (prompt maestro + docs 01–10)
├── StyleMapBackend\     repo backend (Java 25 / Spring Boot 4.2)
├── StyleMapFrontend\    repo frontend (web Angular 22 + móvil Expo SDK 58)
├── compose.yaml         PostgreSQL 18 + Mailpit + backend + web
├── .env.example         copia a .env (up.ps1 lo hace solo)
└── up.ps1 · down.ps1 · logs.ps1 · status.ps1 · test.ps1 · reset-db.ps1
```

## Requisitos
- Docker Desktop en ejecución (con WSL 2). Es lo único obligatorio: el backend se compila con Java 25 dentro de Docker.
- Node.js 24 (ya instalado) para desarrollar web y móvil fuera de Docker.
- Opcional: JDK 25 si quieres compilar/depurar el backend desde el IDE.

## Comandos (PowerShell, desde `C:\StyleMap`)
| Acción | Comando |
|---|---|
| Construir y levantar todo | `.\up.ps1` |
| Levantar sin reconstruir | `.\up.ps1 -NoBuild` |
| Estado + chequeo HTTP | `.\status.ps1` |
| Logs (todos / uno) | `.\logs.ps1` · `.\logs.ps1 backend` |
| Detener (conserva datos) | `.\down.ps1` |
| Pruebas | `.\test.ps1` · `.\test.ps1 -Only backend\|web\|mobile` |
| Respaldo de la BD local | `.\backup.ps1` (en `backups\`, no borra nada) |
| Borrar y recrear la BD local | `.\reset-db.ps1` (pide escribir BORRAR) |

Si PowerShell bloquea los scripts: `Set-ExecutionPolicy -Scope CurrentUser RemoteSigned`.

## URLs locales (verificadas el 2026-12-10)
| Servicio | URL |
|---|---|
| Web | http://localhost:4280 |
| API health | http://localhost:8085/actuator/health |
| API info | http://localhost:8085/api/v1/system/info |
| Swagger UI | http://localhost:8085/swagger-ui.html |
| Mailpit | http://localhost:8025 |
| PostgreSQL | `localhost:55432` (solo 127.0.0.1; usuario/clave en `.env`) |

Los puertos evitan los que ya usan otros contenedores del equipo (5432, 3000, 8000–8002, 9000…). Se cambian en `.env`.

## Problemas frecuentes
- **"Docker no responde"**: abre Docker Desktop y espera a que diga *Engine running*.
- **Puerto ocupado**: cambia `API_PORT`, `WEB_PORT`, `DB_HOST_PORT` o `MAILPIT_*` en `.env` y vuelve a ejecutar `.\up.ps1`.
- **Backend unhealthy**: `.\logs.ps1 backend` (errores de Flyway o de conexión a BD aparecen ahí).
- **`docker compose down -v`** borra la base de datos: úsalo solo a propósito (o `.\reset-db.ps1`).

## Guía de pruebas
Paso a paso para probar todo (web, correos, pagos simulados, filas, citas cruzadas y la app móvil en el teléfono): `StyleMapFrontend\docs\guia-de-pruebas-local.md`.

## Usuarios demo (solo local, inseguros a propósito)
Se crean al arrancar con `DEMO_SEED=true` (valor por defecto en local). Contraseña de todos: `StyleMap-Demo-2026`.

| Correo | Rol |
|---|---|
| duena.a@demo.stylemap.local | Propietaria de **Barberia A** (sedes Centro y Norte) |
| admin.sede@demo.stylemap.local | Admin solo de la sede **Barberia A - Centro** |
| dueno.b@demo.stylemap.local | Propietario de **Salon B** (sede Chapinero) |
| profesional@demo.stylemap.local | "Pablo Barbero": perfil público, vinculado a Barberia A (Centro) y a Salon B (Chapinero), más su espacio independiente. Cada negocio ve solo su propio vínculo |
| cliente@demo.stylemap.local | Cliente sin roles |
| moderador@demo.stylemap.local | Plataforma (moderación, planes, notificaciones) |
| dueno.c@demo.stylemap.local | Propietario de **Estetica C** (sede Usaquen), plan Negocio Basic, anticipo 20 % |
| duena.d@demo.stylemap.local | Propietaria de **Spa D** (sede Salitre), plan Negocio Enterprise, gestiona cuentas corporativas |
| indep.free@demo.stylemap.local | "Laura Libre": independiente en plan Profesional Free |
| indep.basic@demo.stylemap.local | "Diego Barber": independiente en Profesional Basic con anticipo 30 % |
| indep.pro@demo.stylemap.local | "Sofia Estilista": Profesional Pro (destacada); también trabaja en Estetica C con su correo personal |
| marta@spa-d.demo.stylemap.local | Cuenta corporativa activa gestionada por Spa D |
| julian@spa-d.demo.stylemap.local | Cuenta corporativa sin activar (enlace en Mailpit) |
| cliente2@demo.stylemap.local | "Tomas Cliente" con citas en Estetica C, Spa D y con Laura |

Nunca actives `DEMO_SEED` fuera de tu equipo.

## Seguridad
`.env` contiene la clave local de PostgreSQL y el `JWT_SECRET` (ambos generados por `up.ps1`) y nunca va a Git.
