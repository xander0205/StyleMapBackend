# ADR-0024: StyleMap solo cobra la suscripción, con PSE

- Estado: aceptado (2026-12-14)
- Contexto: Alexander pidió (resumen):
  - El medio de pago solo aparece al elegir un plan o renovar la suscripción, en una página propia que lleva a la
    pasarela PSE.
  - StyleMap no captura ni recibe dinero de los servicios de profesionales o negocios: solo cobra la suscripción a la
    plataforma según el plan.
  - Quitar la funcionalidad de cobro a profesionales y negocios. Ellos sí definen el precio de sus servicios.

## Decisiones
- **Página de pago** `/pagar-plan?para=negocio|profesional&negocio=<id>&plan=<código>`:
  - Muestra el plan, su precio mensual, lo que incluye y si es una renovación.
  - Pide los datos de PSE (banco, tipo de persona, documento) y lleva al banco. En local el banco es simulado.
  - Se llega desde "Cambiar a …" o "Renovar" en Ajustes y plan, y desde Empezar al elegir un plan con costo.
  - Los planes gratis se activan sin pasar por la página de pago.
- **Solo PSE en la interfaz:** se quitó la opción "Tarjeta (simulada)". El backend conserva el método CARD
  simulado para sus pruebas automáticas; no se ofrece en ninguna pantalla.
- **Anticipos de servicios apagados** con `stylemap.payments.service-deposits-enabled` (por defecto `false`):
  - Configurar un anticipo mayor a 0 responde 409 `SERVICE_PAYMENTS_DISABLED`. La política se lee como 0 %.
  - Pagar un anticipo responde 409 `SERVICE_PAYMENTS_DISABLED`, y "anticipos pendientes" vuelve vacío.
  - Los planes ya no muestran "cobro de anticipos".
  - Se quitó de la web: anticipo por sede, anticipo de la agenda independiente, pagos recibidos, reembolsos, y en
    el cliente "Anticipos pendientes" y "Mis pagos".
- **Sin borrar datos:** no hay migración. Los pagos, reembolsos y porcentajes guardados se conservan en la base. Si
  una cita que ya tenía anticipo pagado se cancela, el reembolso automático sigue funcionando.
- **Precios:** sin cambios. Negocios y profesionales siguen definiendo el precio de sus servicios.

## Consecuencias
- Los pagos que ve un negocio o un profesional en Ajustes y plan son solo los de su suscripción.
- Las pruebas de anticipos existentes siguen corriendo con la bandera encendida, para no perder esa cobertura si
  algún día se reactiva.
- PENDIENTE: pago del plan desde la app. Por ahora la app indica que se paga en la web.
