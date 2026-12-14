# 06 — Reservas, turnos inteligentes, no-show y notificaciones

## 1. Modalidades

### Cita con hora
Cliente elige sede, servicio(s), fecha/hora y profesional o asignación automática. Se confirma tras revalidar disponibilidad. Se informa duración estimada, política de cancelación y estado.

### Turno inteligente
Cliente solicita servicio y entra a una cola. Puede esperar en el establecimiento o retirarse y recibir avisos. La ETA es dinámica y debe mostrarse como estimación/rango, nunca como garantía.

Cada sede decide si habilita una o ambas modalidades.

## 2. Estrategias de cola

### Por profesional
Cada profesional habilitado mantiene su fila. El cliente puede escoger profesional si la sede lo permite.

### Compartida
El cliente solicita servicio y el sistema asigna al primer profesional elegible según habilidades, carga, disponibilidad del contexto, prioridad y reglas transparentes.

Las dos estrategias deben coexistir mediante `queue.strategy`, configurable por sede/servicio.

## 3. Flujo de turno

1. Cliente selecciona servicio/sede y modalidad.
2. Sistema valida elegibilidad y horario de operación.
3. Crea ticket idempotente.
4. Calcula posición y ETA.
5. Confirma y comunica reglas.
6. Recalcula ETA ante inicio/fin, retraso, cancelación, no-show, reasignación o alta/baja de profesionales.
7. Notifica “se aproxima tu turno” y “acércate ahora” según umbrales configurables.
8. Profesional marca inicio y fin.
9. Se registra historial append-only.

## 4. No-show y liberación parcial

- Cada sede configura tolerancia, avisos y quién puede declarar no-show.
- Notificar antes de vencer la tolerancia.
- Al vencer, marcar `NO_SHOW`, conservar reserva/ticket e historial.
- No liberar indiscriminadamente todo el intervalo: calcular el tiempo remanente aprovechable.
- La elegibilidad del siguiente servicio considera duración, buffers, profesional, recursos y cierre.
- Notificar al siguiente cliente elegible si puede adelantarse.
- No borrar reserva histórica.
- Registrar motivo, actor, momento y efectos en fila/agenda.

## 5. Gestión operativa

Administrador autorizado puede:
- abrir/cerrar agenda de sede;
- cerrar agenda de profesional dentro de esa sede/contexto;
- crear bloqueos;
- cancelar, reprogramar o reasignar;
- pausar/reabrir fila;
- gestionar retrasos y lista de espera;
- activar/desactivar reservas online;
- registrar no-show;
- notificar cambios.

Profesional puede solicitar cancelación y ejecutar acciones permitidas por su rol/política. Nunca puede operar agenda de otro negocio.

## 6. Notificaciones

Eventos mínimos:
- reserva solicitada/confirmada/rechazada;
- recordatorio;
- cambio/cancelación/reprogramación;
- turno creado;
- posición/ETA actualizada cuando cambie materialmente;
- aproximación del turno;
- llamado para acercarse;
- no-show;
- liberación/adelanto;
- inicio/finalización;
- pago/reembolso cuando exista.

Canales por adaptador:
- in-app;
- email;
- push;
- SMS/WhatsApp solo mediante proveedor configurado y consentimiento/condiciones aplicables.

En local, usar Mailpit/log/mock. No simular que un SMS o WhatsApp real fue enviado si no hay proveedor.

## 7. Arquitectura de notificaciones

- Transactional Outbox dentro de la transacción de negocio.
- Worker idempotente con reintentos y dead-letter lógico.
- Plantillas versionadas y localización es-CO.
- Preferencias de canal y tipo.
- No incluir detalles de otras agendas en notificaciones.
- Evitar spam: deduplicación, throttling y notificación solo ante cambios materiales.
