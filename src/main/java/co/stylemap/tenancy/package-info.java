/**
 * Modulo tenancy: Tenants y operating contexts (BUSINESS_BRANCH | INDEPENDENT): raiz de aislamiento (Fase 2).
 *
 * <p>Estructura hexagonal: {@code domain}, {@code application}, {@code infrastructure}, {@code interfaces}.
 * Otros modulos solo consumen sus interfaces de aplicacion, nunca sus repositorios internos.
 */
package co.stylemap.tenancy;
