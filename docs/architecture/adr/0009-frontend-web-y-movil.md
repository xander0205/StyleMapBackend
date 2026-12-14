# ADR-0009 — Web Angular y móvil Expo en el mismo repositorio frontend

- Estado: Aceptado (2026-12-10)

## Decisión
- `StyleMapFrontend/web`: Angular 22 standalone, signals, routing lazy por áreas (explorar, cliente, profesional, negocio, organización, plataforma), locale `es-CO`, Vitest para unitarias y Playwright para E2E (Fase 2+). Guards solo como ayuda de UX.
- `StyleMapFrontend/mobile`: Expo SDK 58 + React Native 0.88 + TypeScript; Expo Router a partir de Fase 2.
- No se comparte UI entre web y móvil; se comparte el contrato: cliente tipado generado desde `/v3/api-docs` del backend (Fase 2; en Fase 1 los tipos del único endpoint están escritos a mano).
- Push con adaptador y credenciales externas; mock local sin credenciales.
