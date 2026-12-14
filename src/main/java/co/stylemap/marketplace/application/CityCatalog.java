package co.stylemap.marketplace.application;

import co.stylemap.shared.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Ciudades de Colombia para el autocompletar de la busqueda ("cart" -> Cartagena, Bolivar). Sin tildes ni mayusculas.
 * Orden: el nombre empieza por el texto, luego una palabra del nombre, luego el departamento; capitales primero.
 */
@Service
public class CityCatalog {

    public record City(String id, String name, String department, String label, long branchCount) {
    }

    private final JdbcClient jdbc;

    public CityCatalog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<City> search(String q, int limit) {
        String clean = q == null ? "" : q.strip().replace("\\", "").replace("%", "").replace("_", "");
        if (clean.length() > 60) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "QUERY_TOO_LONG", "Busqueda demasiado larga.");
        }
        int n = Math.max(1, Math.min(limit <= 0 ? 8 : limit, 20));
        return jdbc.sql("""
                select c.id, c.name, c.department,
                       (select count(*) from branch b join business bz on bz.id = b.business_id
                        where b.city_id = c.id and b.status = 'ACTIVE' and bz.status = 'ACTIVE') as branches,
                       case when sm_search_key(c.name) like sm_search_key(:q) || '%' then 0
                            when sm_search_key(c.name) like '% ' || sm_search_key(:q) || '%' then 1
                            else 2 end as rank
                from city c
                where :q = '' or c.search_key like '%' || sm_search_key(:q) || '%'
                order by rank, branches desc, c.capital desc, c.name
                limit :n
                """).param("q", clean).param("n", n)
                .query((rs, i) -> new City(rs.getString(1), rs.getString(2), rs.getString(3),
                        label(rs.getString(2), rs.getString(3)), rs.getLong(4)))
                .list();
    }

    /** "Cartagena, Bolivar"; para Bogota el departamento ya incluye el nombre: "Bogota, D.C.". */
    static String label(String name, String department) {
        return department.startsWith(name) ? department : name + ", " + department;
    }
}
