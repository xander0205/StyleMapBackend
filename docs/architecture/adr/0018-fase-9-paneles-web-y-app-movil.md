# ADR-0018 — Fase 9: precios propios en la web, fila de sede para el profesional y app móvil sin dependencias nuevas

Estado: aceptado (2026-12-11). Complementa ADR-0009 (web y móvil), ADR-0013 (fila) y ADR-0017.

## Contexto
La Fase 9 del roadmap pide completar los paneles Angular y los flujos móviles Expo. En la web faltaban dos piezas que
ya tenía la API: que el negocio fije qué servicios hace cada profesional con precio y duración propios (y por sede), y
que el profesional opere la fila de las sedes donde trabaja. La app móvil solo mostraba el estado de la API.

Restricción vigente: no instalar software ni dependencias nuevas sin aprobación del dueño del producto. ADR-0009 planeó
Expo Router y `expo-secure-store`, que no están en `package.json`.

## Decisión
1. **Web, precios propios.** En "Equipo", cada profesional activo tiene "Servicios y precios": marca qué servicios del
   negocio realiza y, si se quiere, precio y minutos propios en ese negocio. En "Oferta por sede", cada servicio tiene
   precio y minutos propios de la sede. Precio efectivo al reservar: profesional > sede > base (sin cambios en reglas).
   Nuevo `GET /business-professionals/{id}/services` (requiere `STAFF_MANAGE` del negocio; 404 fuera de contexto).
2. **Web, fila de sede para el profesional.** "Fila de hoy en mis sedes" en Profesional: elige la sede, llama al
   siguiente turno que le corresponde y empieza, marca no llegó o termina SUS turnos. Nuevo `GET /me/queue-branches`:
   solo sedes con vínculo activo, asignación activa y fila habilitada.
3. **App móvil sin dependencias nuevas.**
   - Cliente HTTP propio con `X-Client-Type: mobile`: el refresh token llega en el cuerpo y se rota sola una vez ante
     un 401. Tokens en memoria.
   - Navegación por pestañas con una pila por pestaña escrita en la app (Explorar, Mis turnos, Avisos, Profesional,
     Cuenta), con botón atrás de Android.
   - Pantallas de cliente y profesional que consumen los mismos contratos que la web.
4. Al aprobarse, se reemplaza: `expo-secure-store` para persistir el refresh token entre reinicios y Expo Router para
   enlaces profundos (por ejemplo, abrir un turno desde un aviso). El cambio queda acotado a `src/api/client.ts`,
   `src/session.tsx`, `src/nav.tsx` y `App.tsx`.

## Consecuencias
- La app no tiene pruebas de interfaz automatizadas; se verifica con `npm run typecheck` y `npm run smoke:api` (contratos
  reales contra la API local). Probarla en un teléfono requiere Expo Go y exponer la API en la red local.
- Push nativo y pagos de anticipo desde el teléfono quedan PENDIENTES (sin proveedor; los pagos se hacen en la web).

## Actualización (2026-12-12): dependencias aprobadas
El dueño del producto aprobó instalar `expo-secure-store` y `expo-router`. Se instalaron con `npx expo install` (versiones
del SDK 58), junto con sus dependencias nativas (`react-native-screens`, `react-native-safe-area-context`,
`expo-linking`, `expo-constants`) y `react-dom` 19.3.0 (lo exige la resolución de dependencias de Expo Router).
`expo` subió de 58.1.2 a 58.1.3 (parche pedido por `expo-doctor`).
- El refresh token se guarda en SecureStore (`WHEN_UNLOCKED_THIS_DEVICE_ONLY`) y se rota al abrir la app; cerrar
  sesión lo revoca y lo borra. `src/api/client.ts` sigue sin importar Expo (el almacén se registra desde la app).
- Navegación con Expo Router (`app/`): pestañas Explorar, Mis turnos, Avisos, Profesional (solo con perfil profesional)
  y Cuenta, y rutas `/sede/:id`, `/p/:id`, `/reservar/:sede?profesional=`, `/reservar-independiente/:id`,
  `/fila/:sede`, `/fila-profesional/:id`, `/turno/:id`, iguales a la web. Tocar un aviso abre su enlace si la app
  tiene esa pantalla; en la fila, si ya hay un turno activo, se muestra en vez de pedir otro.
- `npm audit` reporta 3 avisos moderados en `minimatch` (herramientas de desarrollo); la "solución" propuesta baja Expo
  a otra versión mayor, así que no se aplica.
