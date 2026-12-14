package co.stylemap.marketplace.interfaces;

import co.stylemap.marketplace.application.CityCatalog;
import co.stylemap.marketplace.application.CityCatalog.City;
import co.stylemap.marketplace.application.MarketplaceService;
import co.stylemap.marketplace.application.MarketplaceService.BranchCard;
import co.stylemap.marketplace.application.MarketplaceService.BranchDetail;
import co.stylemap.marketplace.application.MarketplaceService.BranchQuery;
import co.stylemap.marketplace.application.MarketplaceService.Favorites;
import co.stylemap.marketplace.application.MarketplaceService.Page;
import co.stylemap.marketplace.application.MarketplaceService.ProfessionalCard;
import co.stylemap.marketplace.application.MarketplaceService.ProfessionalOverview;
import co.stylemap.marketplace.application.MarketplaceService.ProfessionalQuery;
import co.stylemap.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Marketplace")
public class MarketplaceController {

    private final MarketplaceService marketplace;
    private final CityCatalog cities;

    public MarketplaceController(MarketplaceService marketplace, CityCatalog cities) {
        this.marketplace = marketplace;
        this.cities = cities;
    }

    @GetMapping("/public/cities")
    @Operation(summary = "Ciudades de Colombia para el autocompletar (ej. q=cart -> Cartagena, Bolivar)",
            operationId = "searchCities")
    public List<City> cities(@RequestParam(required = false) String q, @RequestParam(defaultValue = "8") int limit) {
        return cities.search(q, limit);
    }

    @GetMapping("/public/search/branches")
    @Operation(summary = "Buscar sedes por texto (negocio, sede, servicio o ciudad), ciudad, distancia y calificacion",
            operationId = "searchBranches")
    public Page<BranchCard> searchBranches(@RequestParam(required = false) String q, @RequestParam(required = false) String city,
            @RequestParam(required = false) String cityId,
            @RequestParam(required = false) Double lat, @RequestParam(required = false) Double lng,
            @RequestParam(required = false) Double radiusKm, @RequestParam(required = false) Double minRating,
            @RequestParam(defaultValue = "relevance") String sort, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return marketplace.searchBranches(new BranchQuery(q, city, cityId, lat, lng, radiusKm, minRating, sort, page, size));
    }

    @GetMapping("/public/search/professionals")
    @Operation(summary = "Buscar profesionales con perfil publico", operationId = "searchProfessionals")
    public Page<ProfessionalCard> searchProfessionals(@RequestParam(required = false) String q,
            @RequestParam(required = false) String specialty, @RequestParam(required = false) String city,
            @RequestParam(required = false) String cityId,
            @RequestParam(required = false) Double minRating, @RequestParam(defaultValue = "relevance") String sort,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return marketplace.searchProfessionals(new ProfessionalQuery(q, specialty, city, cityId, minRating, sort, page, size));
    }

    @GetMapping("/public/branches/{branchId}")
    @Operation(summary = "Ficha publica de la sede", operationId = "getPublicBranch")
    public BranchDetail branch(@PathVariable UUID branchId) {
        return marketplace.branch(branchId);
    }

    @GetMapping("/public/professionals/{userId}/overview")
    @Operation(summary = "Reputacion y lugares de atencion del profesional (perfil publico)",
            operationId = "getProfessionalOverview")
    public ProfessionalOverview professional(@PathVariable UUID userId) {
        return marketplace.professional(userId);
    }

    @GetMapping("/me/favorites")
    @Operation(summary = "Mis sedes favoritas y profesionales que sigo", operationId = "getMyFavorites")
    public Favorites favorites() {
        return marketplace.favorites(CurrentUser.id());
    }

    @PutMapping("/me/favorites/branches/{branchId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "addFavoriteBranch")
    public void addFavorite(@PathVariable UUID branchId) {
        marketplace.addFavorite(CurrentUser.id(), branchId);
    }

    @DeleteMapping("/me/favorites/branches/{branchId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "removeFavoriteBranch")
    public void removeFavorite(@PathVariable UUID branchId) {
        marketplace.removeFavorite(CurrentUser.id(), branchId);
    }

    @PutMapping("/me/follows/professionals/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "followProfessional")
    public void follow(@PathVariable UUID userId) {
        marketplace.follow(CurrentUser.id(), userId);
    }

    @DeleteMapping("/me/follows/professionals/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "unfollowProfessional")
    public void unfollow(@PathVariable UUID userId) {
        marketplace.unfollow(CurrentUser.id(), userId);
    }
}
