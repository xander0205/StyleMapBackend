package co.stylemap.accesscontrol.domain;

import java.util.UUID;

/**
 * Ubicacion de un recurso en la jerarquia tenant > organizacion > negocio > sede.
 * Se construye SIEMPRE desde datos cargados de la BD, nunca desde IDs enviados por el cliente.
 */
public record ResourceScope(UUID tenantId, UUID organizationId, UUID businessId, UUID branchId) {

    public static ResourceScope organization(UUID tenantId, UUID organizationId) {
        return new ResourceScope(tenantId, organizationId, null, null);
    }

    public static ResourceScope business(UUID tenantId, UUID businessId) {
        return new ResourceScope(tenantId, null, businessId, null);
    }

    public static ResourceScope branch(UUID tenantId, UUID businessId, UUID branchId) {
        return new ResourceScope(tenantId, null, businessId, branchId);
    }
}
