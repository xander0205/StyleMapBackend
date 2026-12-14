/**
 * Modulo scheduling: Jornadas, disponibilidad publicada, excepciones, bloqueos, cierres y recursos POR CONTEXTO. Sin exclusion global por profesional (Fase 4).
 *
 * <p>Estructura hexagonal: {@code domain}, {@code application}, {@code infrastructure}, {@code interfaces}.
 * Otros modulos solo consumen sus interfaces de aplicacion, nunca sus repositorios internos.
 */
package co.stylemap.scheduling;
