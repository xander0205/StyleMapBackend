/**
 * Modulo notifications: Transactional outbox, worker idempotente, canales por adaptador y preferencias (Fase 8).
 *
 * <p>Estructura hexagonal: {@code domain}, {@code application}, {@code infrastructure}, {@code interfaces}.
 * Otros modulos solo consumen sus interfaces de aplicacion, nunca sus repositorios internos.
 */
package co.stylemap.notifications;
