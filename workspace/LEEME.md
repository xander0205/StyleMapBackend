# Workspace para desplegar StyleMap en otro equipo

Estos archivos van en la carpeta padre de los dos repositorios. Para levantar el proyecto en otro equipo:

```powershell
mkdir C:\StyleMap; cd C:\StyleMap
git clone https://github.com/xander0205/StyleMapBackend.git
git clone https://github.com/xander0205/StyleMapFrontend.git
Copy-Item StyleMapBackend\workspace\* . ; Copy-Item StyleMapBackend\workspace\.env.example .
.\up.ps1
```

- `up.ps1` crea `.env` a partir de `.env.example` con una clave de base de datos aleatoria. `.env` nunca se sube a Git.
- El único requisito es Docker Desktop. El backend se compila con Java 25 dentro de Docker.
- Las URLs, los comandos y los usuarios demo están en `README.md`.
- Para producción, usa `StyleMapBackend/deploy/` (`compose.prod.yaml`, `Caddyfile`, `.env.prod.example`).
