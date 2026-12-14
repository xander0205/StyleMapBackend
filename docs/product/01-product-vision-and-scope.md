# 01 — Visión, usuarios y alcance de StyleMap

## 1. Visión

StyleMap es una plataforma SaaS y marketplace para descubrir, reservar y gestionar servicios de barberías, peluquerías, salones de belleza y profesionales especializados. Conecta clientes, profesionales independientes, negocios, sedes y organizaciones con varias marcas.

Canales previstos:
- Aplicación web responsive para clientes, profesionales y administración de negocios.
- Aplicación móvil para clientes y profesionales (Android/iOS mediante React Native + Expo).
- Backend API central.

## 2. Actores

- Cliente: descubre servicios, negocios y profesionales; reserva, se registra en filas, paga cuando esté habilitado, consulta historial y califica.
- Profesional: administra perfil, especialidades, portafolio y su disponibilidad independiente; opera dentro de uno o varios negocios sin revelar a cada negocio sus otros compromisos.
- Administrador de sede: configura catálogo local, jornadas, agendas, turnos, filas, reservas, personal y reglas operativas de su sede.
- Administrador de negocio: gestiona una o varias sedes, equipo, servicios, planes, reportes y permisos.
- Administrador de organización: gestiona varias marcas y negocios/sedes bajo una organización.
- Administrador de plataforma: administra tenants, planes, moderación, soporte, fraude, configuración global y auditoría.

## 3. Modelo comercial

- SaaS + marketplace.
- Cliente: funciones esenciales gratuitas.
- Negocios/profesionales: plan gratuito y planes pagos con límites y módulos escalables.
- No fijar precios definitivos todavía. Validar disposición de pago en Colombia, tamaño del negocio, número de profesionales, costos de notificación, pasarela y valor percibido.
- Diseñar planes con feature entitlements y límites configurables en base de datos, no con condiciones de plan dispersas en código.
- Soportar negocio independiente con varias sedes y organización con múltiples marcas/sedes.

## 4. Capacidades funcionales

1. Identidad, autenticación, autorización y perfiles.
2. Marketplace: búsqueda, filtros, geolocalización cuando exista permiso, perfiles y portafolios.
3. Organizaciones, marcas, negocios y sedes.
4. Catálogo: categorías, servicios, duración, precio, requisitos y recursos.
5. Profesionales, especialidades, habilidades y asignaciones por sede.
6. Agenda por contexto, jornadas, reglas recurrentes, excepciones y bloqueos.
7. Citas programadas con hora.
8. Turnos inteligentes y filas dinámicas.
9. Servicios múltiples secuenciales en una reserva.
10. Asignación manual o automática de profesional.
11. Pagos, anticipos, reembolsos y cupones mediante adaptadores.
12. Reseñas globales y contextuales.
13. Notificaciones y preferencias.
14. Suscripciones, planes y métricas de uso.
15. Auditoría, reportes y paneles operativos.

## 5. Fuera del alcance inicial

- Microservicios distribuidos.
- Kubernetes.
- IA generativa como requisito para reservar.
- Integración real obligatoria con WhatsApp sin proveedor y credenciales.
- Contabilidad/ERP completo.
- Nómina y liquidación laboral.
- Garantizar que la disponibilidad publicada por un profesional independiente esté libre de compromisos que mantiene en otros contextos.
- Compartir información entre negocios sin consentimiento explícito.

## 6. Experiencia del cliente

El cliente debe poder:
- Buscar por servicio, ubicación, negocio, sede o profesional.
- Ver precio, duración, ubicación, reputación contextual y global.
- Elegir cita con hora o solicitar turno inteligente si el establecimiento lo permite.
- Elegir profesional o aceptar asignación automática.
- Reservar varios servicios secuenciales cuando la operación lo soporte.
- Recibir confirmación, recordatorios, avisos de aproximación y cambios.
- Cancelar o reprogramar conforme a políticas.
- Consultar historial y calificar después de la atención.

## 7. Experiencia del profesional

- Un solo usuario/identidad global.
- Perfil público profesional independiente opcional.
- Relación separada con cada negocio/sede.
- Agenda independiente y calendarios operativos separados por contexto.
- Vista privada consolidada de sus propios compromisos, visible solo al profesional.
- Puede publicar disponibilidad independiente y decidir qué franjas ofrece.
- Puede solicitar cancelación de una cita del negocio según política.
- No debe poder ver clientes, ventas, turnos ni datos de otro negocio por pertenecer al mismo sistema.
