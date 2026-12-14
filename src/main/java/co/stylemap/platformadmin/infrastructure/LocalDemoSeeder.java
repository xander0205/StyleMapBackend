package co.stylemap.platformadmin.infrastructure;

import co.stylemap.accesscontrol.domain.Role;
import co.stylemap.billing.application.BillingService;
import co.stylemap.booking.application.BookingService;
import co.stylemap.booking.application.BookingService.BookCommand;
import co.stylemap.catalog.application.CatalogService;
import co.stylemap.catalog.application.CatalogService.NewService;
import co.stylemap.catalog.application.IndependentCatalogService;
import co.stylemap.identity.application.AuthService;
import co.stylemap.media.application.ImageStore;
import co.stylemap.identity.infrastructure.UserAccountRepository;
import co.stylemap.organizations.application.OrganizationModels.BranchView;
import co.stylemap.organizations.application.OrganizationModels.BusinessView;
import co.stylemap.organizations.application.OrganizationService;
import co.stylemap.organizations.application.OrganizationService.NewBranch;
import co.stylemap.payments.application.PaymentService;
import co.stylemap.payments.application.PaymentService.PayWith;
import co.stylemap.professionals.application.EngagementService;
import co.stylemap.professionals.application.ManagedProfessionalService;
import co.stylemap.professionals.application.ManagedProfessionalService.NewManaged;
import co.stylemap.professionals.application.WorkHistoryService;
import co.stylemap.professionals.application.WorkHistoryService.Decision;
import co.stylemap.professionals.application.WorkHistoryService.NewClaim;
import co.stylemap.professionals.application.ProfessionalProfileService;
import co.stylemap.scheduling.application.ScheduleService;
import co.stylemap.scheduling.application.ScheduleService.ItemRequest;
import co.stylemap.scheduling.domain.ScheduleKind;
import co.stylemap.tenancy.application.ContextService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/**
 * Datos demo SOLO para el perfil local y solo si DEMO_SEED=true. Credenciales inseguras a proposito:
 * jamas activar en otro entorno. Idempotente por fase: cada bloque se salta si ya existe.
 */
@Component
@Profile("local")
@ConditionalOnProperty(name = "stylemap.demo.seed", havingValue = "true")
public class LocalDemoSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LocalDemoSeeder.class);
    static final String DOMAIN = "@demo.stylemap.local";

    private final AuthService auth;
    private final UserAccountRepository users;
    private final OrganizationService orgs;
    private final ContextService contexts;
    private final ProfessionalProfileService profiles;
    private final EngagementService engagements;
    private final CatalogService catalog;
    private final IndependentCatalogService independent;
    private final ScheduleService schedules;
    private final BookingService booking;
    private final JdbcClient jdbc;
    private final String password;
    private final BillingService billing;
    private final PaymentService payments;
    private final ManagedProfessionalService managed;
    private final WorkHistoryService work;
    private final PasswordEncoder encoder;
    private final ImageStore images;
    private final org.springframework.transaction.PlatformTransactionManager tx;
    private final co.stylemap.queue.application.QueueService queues;

    public LocalDemoSeeder(AuthService auth, UserAccountRepository users, OrganizationService orgs, ContextService contexts,
            ProfessionalProfileService profiles, EngagementService engagements, CatalogService catalog,
            IndependentCatalogService independent, ScheduleService schedules, BookingService booking, JdbcClient jdbc,
            @Value("${stylemap.demo.password:StyleMap-Demo-2026}") String password, BillingService billing,
            PaymentService payments, ManagedProfessionalService managed, WorkHistoryService work, PasswordEncoder encoder,
            org.springframework.transaction.PlatformTransactionManager tx, ImageStore images,
            co.stylemap.queue.application.QueueService queues) {
        this.queues = queues;
        this.images = images;
        this.tx = tx;
        this.billing = billing;
        this.payments = payments;
        this.managed = managed;
        this.work = work;
        this.encoder = encoder;
        this.auth = auth;
        this.users = users;
        this.orgs = orgs;
        this.contexts = contexts;
        this.profiles = profiles;
        this.engagements = engagements;
        this.catalog = catalog;
        this.independent = independent;
        this.schedules = schedules;
        this.booking = booking;
        this.jdbc = jdbc;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedPhase2();
        seedPhase3();
        seedPhase4();
        seedPhase5();
        seedPhase6();
        seedPhase7();
        seedPlanTestPrices();
        try {
            // Todo o nada: si algo falla no queda un escenario a medias y se reintenta en el proximo arranque.
            new org.springframework.transaction.support.TransactionTemplate(tx).executeWithoutResult(t -> seedTestScenario());
        } catch (RuntimeException e) {
            log.error("Datos DEMO del escenario de pruebas incompletos: {}", e.toString(), e);
        }
        try {
            new org.springframework.transaction.support.TransactionTemplate(tx).executeWithoutResult(t -> seedAgendaModes());
        } catch (RuntimeException e) {
            log.error("Datos DEMO de modalidades incompletos: {}", e.toString(), e);
        }
        try {
            new org.springframework.transaction.support.TransactionTemplate(tx).executeWithoutResult(t -> seedCitiesAndMedia());
        } catch (RuntimeException e) {
            log.error("Datos DEMO de ciudades e imagenes incompletos: {}", e.toString(), e);
        }
        try {
            new org.springframework.transaction.support.TransactionTemplate(tx).executeWithoutResult(t -> seedQueueDemo());
        } catch (RuntimeException e) {
            log.error("Datos DEMO de filas (Turno Ya) incompletos: {}", e.toString(), e);
        }
        try {
            new org.springframework.transaction.support.TransactionTemplate(tx).executeWithoutResult(t -> seedQueueLines());
        } catch (RuntimeException e) {
            log.error("Datos DEMO de filas por servicio incompletos: {}", e.toString(), e);
        }
    }

    /**
     * Ajuste 2026-12-13: Turno Ya Galerias organiza su fila en dos: "Corte rapido" (Corte express) y "Corte y barba"
     * (los dos servicios que ofrece esa sede). Las otras sedes siguen con la fila unica. Solo si Galerias aun no tiene filas.
     */
    private void seedQueueLines() {
        if (!users.existsByEmail("dueno.fila" + DOMAIN)) {
            return;
        }
        UUID biz = businessId("Turno Ya");
        UUID galerias = branchId(biz, "Galerias");
        Boolean has = jdbc.sql("""
                select exists(select 1 from queue_line l join queue q on q.id = l.queue_id where q.branch_id = :b)
                """).param("b", galerias).query(Boolean.class).single();
        if (Boolean.TRUE.equals(has)) {
            return;
        }
        java.util.function.Function<String, UUID> svc = n -> jdbc.sql(
                "select id from service where business_id = :b and name = :n").param("b", biz).param("n", n)
                .query(UUID.class).single();
        queues.updateLines(id("dueno.fila"), galerias, List.of(
                new co.stylemap.queue.application.QueueService.LineInput(null, "Corte rapido", List.of(svc.apply("Corte express"))),
                new co.stylemap.queue.application.QueueService.LineInput(null, "Corte y barba", List.of(svc.apply("Corte y barba")))));
        log.warn("Datos DEMO: Turno Ya Galerias con filas 'Corte rapido' y 'Corte y barba'.");
    }

    /**
     * Ajuste 2026-12-13: negocio de muestra "Turno Ya" para ver el semaforo de la fila. Tres sedes abiertas todos los
     * dias de 06:00 a 23:00: Galerias (verde), Teusaquillo (amarillo) y Kennedy (rojo). {@link DemoQueueFiller} les
     * pone clientes demo en la fila del dia. Pablo trabaja tambien en Galerias (entre semana 17:30-21:00) y tiene citas
     * en sus agendas y una reserva como cliente, para ver su calendario por pestanas. Aditivo e idempotente.
     */
    private void seedQueueDemo() {
        if (users.existsByEmail("dueno.fila" + DOMAIN) || !users.existsByEmail("indep.basic" + DOMAIN)) {
            return;
        }
        auth.register("dueno.fila" + DOMAIN, password, "Felipe Dueno (Turno Ya)");
        for (int i = 1; i <= DemoQueueFiller.CUSTOMERS; i++) {
            auth.register(DemoQueueFiller.customer(i) + DOMAIN, password, "Cliente Fila %02d".formatted(i));
        }
        users.flush();
        UUID owner = id("dueno.fila");
        UUID pablo = id("profesional");
        BusinessView biz = orgs.createBusiness(owner, "Turno Ya", null, null, null);
        billing.changePlan(owner, biz.id(), "BUSINESS", "demo-plan-turno-ya", PayWith.card(null));
        Object[][] places = {{"Galerias", "Cl 53 # 27-40", 4.6405, -74.0770}, {"Teusaquillo", "Cra 17 # 39-15", 4.6280, -74.0700},
                {"Kennedy", "Av 1 de Mayo # 72-30", 4.6290, -74.1500}};
        UUID[] branches = new UUID[3];
        for (int i = 0; i < 3; i++) {
            BranchView br = orgs.createBranch(owner, biz.id(), new NewBranch((String) places[i][0], (String) places[i][1],
                    null, "bogota-bogota-d-c", null, true, true));
            jdbc.sql("update branch set latitude = :lat, longitude = :lng where id = :id").param("lat", places[i][2])
                    .param("lng", places[i][3]).param("id", br.id()).update();
            branches[i] = br.id();
        }
        UUID cabello = catalog.createCategory(owner, biz.id(), "Cabello", 1).id();
        UUID express = catalog.createService(owner, biz.id(), new NewService(cabello, "Corte express", null, 30, 0, 0,
                new BigDecimal("20000"), "COP")).id();
        UUID corteBarba = catalog.createService(owner, biz.id(), new NewService(cabello, "Corte y barba", null, 60, 0, 0,
                new BigDecimal("35000"), "COP")).id();
        UUID color = catalog.createService(owner, biz.id(), new NewService(cabello, "Corte y color", null, 120, 0, 0,
                new BigDecimal("90000"), "COP")).id();
        catalog.setBranchOffering(owner, branches[0], express, null, null, true);
        catalog.setBranchOffering(owner, branches[0], corteBarba, null, null, true);
        catalog.setBranchOffering(owner, branches[1], corteBarba, null, null, true);
        catalog.setBranchOffering(owner, branches[2], color, null, null, true);

        // Un barbero por sede (cuentas corporativas), de 06:00 a 23:00 todos los dias.
        String[][] staff = {{"nico", "Nico Barbero", "photo-nico.jpg"}, {"ramiro", "Ramiro Barbero", "photo-ramiro.jpg"},
                {"kevin", "Kevin Colorista", "photo-kevin.jpg"}};
        List<List<UUID>> services = List.of(List.of(express, corteBarba), List.of(corteBarba), List.of(color));
        for (int i = 0; i < 3; i++) {
            String email = staff[i][0] + "@turno-ya.demo.stylemap.local";
            managed.create(owner, biz.id(), new NewManaged(email, staff[i][1], staff[i][1], "Barbero de Turno Ya", null,
                    List.of("BARBERIA")));
            UUID user = users.findByEmail(email).orElseThrow().getId();
            UUID engagement = jdbc.sql("select id from business_professional where professional_user_id = :u and status = 'ACTIVE'")
                    .param("u", user).query(UUID.class).single();
            engagements.assignToBranch(owner, engagement, branches[i]);
            for (UUID svc : services.get(i)) {
                catalog.setProfessionalService(owner, engagement, svc, null, null);
            }
            for (int day = 1; day <= 7; day++) {
                weekly(owner, branches[i], ScheduleKind.WORK_SHIFT, user, day, "06:00", "23:00");
                weekly(owner, branches[i], ScheduleKind.AVAILABILITY_RULE, user, day, "06:00", "23:00");
            }
            UUID img = images.store(null, demoImage(staff[i][2]), ImageStore.Kind.PHOTO);
            jdbc.sql("update professional_profile set photo_image_id = :i where user_id = :u").param("i", img)
                    .param("u", user).update();
        }
        UUID logo = images.store(null, demoImage("logo-turno-ya.png"), ImageStore.Kind.LOGO);
        jdbc.sql("update business set logo_image_id = :i where id = :id").param("i", logo).param("id", biz.id()).update();

        // Pablo tambien atiende en Galerias, despues de Chapinero (sin cruces con sus otras agendas).
        engagements.invite(owner, biz.id(), "profesional" + DOMAIN);
        for (var e : engagements.mine(pablo)) {
            if (e.businessId().equals(biz.id())) {
                engagements.respond(pablo, e.engagementId(), true);
                engagements.assignToBranch(owner, e.engagementId(), branches[0]);
                catalog.setProfessionalService(owner, e.engagementId(), express, null, null);
                catalog.setProfessionalService(owner, e.engagementId(), corteBarba, null, null);
            }
        }
        for (int day = 1; day <= 5; day++) {
            weekly(owner, branches[0], ScheduleKind.WORK_SHIFT, pablo, day, "17:30", "21:00");
            weekly(owner, branches[0], ScheduleKind.AVAILABILITY_RULE, pablo, day, "17:30", "21:00");
        }

        // Citas de la semana en las agendas de Pablo y una reserva suya como cliente con Diego.
        ZoneId zone = ZoneId.of("America/Bogota");
        LocalDate weekday = LocalDate.now(zone).plusDays(1);
        while (weekday.getDayOfWeek() == DayOfWeek.SATURDAY || weekday.getDayOfWeek() == DayOfWeek.SUNDAY) {
            weekday = weekday.plusDays(1);
        }
        LocalDate saturday = LocalDate.now(zone).with(java.time.temporal.TemporalAdjusters.next(DayOfWeek.SATURDAY));
        UUID tomas = id("cliente2");
        UUID camila = id("cliente");
        UUID tinte = jdbc.sql("select id from service where business_id = :b and name = 'Tinte completo'")
                .param("b", businessId("Salon B")).query(UUID.class).single();
        UUID pabloHome = jdbc.sql("""
                select s.id from independent_service s join operating_context c on c.id = s.operating_context_id
                where c.owner_user_id = :u and s.name = 'Corte a domicilio'
                """).param("u", pablo).query(UUID.class).single();
        UUID diegoHome = jdbc.sql("""
                select s.id from independent_service s join operating_context c on c.id = s.operating_context_id
                where c.owner_user_id = :u and s.name = 'Corte y barba a domicilio'
                """).param("u", id("indep.basic")).query(UUID.class).single();
        booking.book(tomas, new BookCommand(branches[0], null, List.of(corteBarba), pablo,
                weekday.atTime(18, 0).atZone(zone).toOffsetDateTime(), false, "Cita demo en Turno Ya"));
        booking.book(tomas, new BookCommand(branchId(businessId("Salon B"), "Chapinero"), null, List.of(tinte), pablo,
                weekday.atTime(13, 0).atZone(zone).toOffsetDateTime(), false, "Cita demo de color"));
        booking.book(camila, new BookCommand(null, pablo, List.of(pabloHome), pablo,
                saturday.atTime(15, 0).atZone(zone).toOffsetDateTime(), false, "Cita demo a domicilio", "AT_HOME",
                "Calle 85 # 11-20 (demo)"));
        booking.book(pablo, new BookCommand(null, id("indep.basic"), List.of(diegoHome), id("indep.basic"),
                saturday.atTime(13, 0).atZone(zone).toOffsetDateTime(), false, "Pablo como cliente", "AT_HOME",
                "Cra 7 # 12-34 (demo)"));
        log.warn("Datos DEMO de filas creados: Turno Ya (Galerias, Teusaquillo, Kennedy) y agendas de Pablo.");
    }

    /**
     * Ajuste 2026-12-13: sedes de Spa D en Cartagena y Medellin (para probar el buscador de ciudades), logos de los
     * negocios demo y fotos ilustradas de los profesionales demo (no son personas reales). Aditivo e idempotente.
     */
    private void seedCitiesAndMedia() {
        List<UUID> spa = jdbc.sql("select id from business where name = 'Spa D' order by created_at limit 1").query(UUID.class).list();
        if (!spa.isEmpty() && !jdbc.sql("select exists(select 1 from branch where business_id = :b and name = 'Bocagrande')")
                .param("b", spa.get(0)).query(Boolean.class).single()) {
            UUID ownerD = id("duena.d");
            UUID masaje = jdbc.sql("select id from service where business_id = :b and name = 'Masaje relajante'")
                    .param("b", spa.get(0)).query(UUID.class).single();
            Object[][] places = {{"Bocagrande", "Av San Martin # 6-40", "cartagena-bolivar", 10.3997, -75.5560},
                    {"El Poblado", "Cra 43A # 7-50", "medellin-antioquia", 6.2088, -75.5677}};
            for (Object[] p : places) {
                BranchView br = orgs.createBranch(ownerD, spa.get(0), new NewBranch((String) p[0], (String) p[1], null,
                        (String) p[2], null, true, false));
                jdbc.sql("update branch set latitude = :lat, longitude = :lng where id = :id").param("lat", p[3])
                        .param("lng", p[4]).param("id", br.id()).update();
                catalog.setBranchOffering(ownerD, br.id(), masaje, null, null, true);
            }
        }
        String[][] logos = {{"Barberia A", "logo-barberia-a.png"}, {"Salon B", "logo-salon-b.png"},
                {"Estetica C", "logo-estetica-c.png"}, {"Spa D", "logo-spa-d.png"}};
        for (String[] l : logos) {
            for (UUID biz : jdbc.sql("select id from business where name = :n and logo_image_id is null").param("n", l[0])
                    .query(UUID.class).list()) {
                UUID img = images.store(null, demoImage(l[1]), ImageStore.Kind.LOGO);
                jdbc.sql("update business set logo_image_id = :i where id = :id").param("i", img).param("id", biz).update();
            }
        }
        String[][] photos = {{"Pablo Barbero", "photo-pablo.jpg"}, {"Laura Libre", "photo-laura.jpg"},
                {"Diego Barber", "photo-diego.jpg"}, {"Sofia Estilista", "photo-sofia.jpg"}, {"Marta", "photo-marta.jpg"},
                {"Julian", "photo-julian.jpg"}};
        for (String[] p : photos) {
            for (UUID user : jdbc.sql("select user_id from professional_profile where display_name = :n and photo_image_id is null")
                    .param("n", p[0]).query(UUID.class).list()) {
                UUID img = images.store(null, demoImage(p[1]), ImageStore.Kind.PHOTO);
                jdbc.sql("update professional_profile set photo_image_id = :i where user_id = :u").param("i", img)
                        .param("u", user).update();
            }
        }
    }

    private static byte[] demoImage(String file) {
        try (var in = LocalDemoSeeder.class.getResourceAsStream("/demo-media/" + file)) {
            if (in == null) {
                throw new IllegalStateException("Falta la imagen demo " + file);
            }
            return in.readAllBytes();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("No se pudo leer la imagen demo " + file, e);
        }
    }

    /**
     * Reservar o tomar turno desde el perfil: Sofia (independiente + Estetica C) atiende entre semana en su lugar de
     * 14 a 16 y a domicilio de 16 a 19, con direccion y zona; Diego atiende solo en su lugar. Aditivo e idempotente.
     */
    private void seedAgendaModes() {
        if (!users.existsByEmail("indep.pro" + DOMAIN)) {
            return;
        }
        UUID sofia = id("indep.pro");
        if (contexts.place(sofia).placeAddress() != null) {
            return;
        }
        contexts.savePlace(sofia, "Calle 93 # 14-20 (demo)", "Local 3, Sofia Studio", "Chico, Chapinero y Usaquen");
        for (int day = 1; day <= 5; day++) {
            schedules.createInIndependent(sofia, ScheduleKind.AVAILABILITY_RULE, new ItemRequest(null, day,
                    LocalTime.of(14, 0), LocalTime.of(16, 0), null, null, null, null, null, "AT_PLACE"));
            schedules.createInIndependent(sofia, ScheduleKind.AVAILABILITY_RULE, new ItemRequest(null, day,
                    LocalTime.of(16, 0), LocalTime.of(19, 0), null, null, null, null, null, "AT_HOME"));
        }
        if (users.existsByEmail("indep.basic" + DOMAIN)) {
            contexts.savePlace(id("indep.basic"), "Carrera 7 # 45-10 (demo)", null, null);
        }
        log.info("Datos DEMO: modalidades a domicilio / en su lugar para Sofia y lugar de Diego.");
    }

    /**
     * Escenario de pruebas antes de la Fase 9 (solo local, aditivo: no toca los datos demo anteriores).
     * Negocios en cada plan, profesionales independientes Free/Basic/Pro, uno vinculado con su correo personal, cuentas
     * corporativas gestionadas (una activa y otra por activar), citas futuras con anticipo, y experiencia laboral en cada
     * estado. Los pagos de planes usan la pasarela simulada con tarjeta (aprobados); no se mueve dinero.
     */
    private void seedTestScenario() {
        if (users.existsByEmail("dueno.c" + DOMAIN)) {
            return;
        }
        auth.register("dueno.c" + DOMAIN, password, "Esteban Dueno (Estetica C)");
        auth.register("duena.d" + DOMAIN, password, "Diana Duena (Spa D)");
        auth.register("indep.free" + DOMAIN, password, "Laura Libre");
        auth.register("indep.basic" + DOMAIN, password, "Diego Independiente");
        auth.register("indep.pro" + DOMAIN, password, "Sofia Estilista");
        auth.register("cliente2" + DOMAIN, password, "Tomas Cliente");
        users.flush(); // los perfiles se guardan por JPA; las consultas JDBC del mismo escenario deben verlos
        UUID ownerC = id("dueno.c");
        UUID ownerD = id("duena.d");
        UUID laura = id("indep.free");
        UUID diego = id("indep.basic");
        UUID sofia = id("indep.pro");
        UUID tomas = id("cliente2");
        UUID camila = id("cliente");

        // Negocios: Estetica C en Basic y Spa D en Enterprise (Barberia A ya esta en Pro y Salon B en Free).
        BusinessView c = orgs.createBusiness(ownerC, "Estetica C", null, null, null);
        BranchView usaquen = orgs.createBranch(ownerC, c.id(), new NewBranch("Usaquen", "Cl 119 # 6-20", "Bogota", null, null, true, true));
        BusinessView d = orgs.createBusiness(ownerD, "Spa D", null, null, null);
        BranchView salitre = orgs.createBranch(ownerD, d.id(), new NewBranch("Salitre", "Av La Esperanza # 68-10", "Bogota", null, null, true, false));
        jdbc.sql("update branch set latitude = 4.6950, longitude = -74.0310 where id = :id").param("id", usaquen.id()).update();
        jdbc.sql("update branch set latitude = 4.6510, longitude = -74.1050 where id = :id").param("id", salitre.id()).update();
        billing.changePlan(ownerC, c.id(), "BASIC", "demo-plan-c", PayWith.card(null));
        billing.changePlan(ownerD, d.id(), "BUSINESS", "demo-plan-d", PayWith.card(null));

        UUID facialC = catalog.createCategory(ownerC, c.id(), "Rostro", 1).id();
        UUID limpieza = catalog.createService(ownerC, c.id(), new NewService(facialC, "Limpieza facial", null, 60, 0, 10,
                new BigDecimal("80000"), "COP")).id();
        UUID cejas = catalog.createService(ownerC, c.id(), new NewService(facialC, "Diseno de cejas", null, 30, 0, 5,
                new BigDecimal("35000"), "COP")).id();
        catalog.setBranchOffering(ownerC, usaquen.id(), limpieza, null, null, true);
        catalog.setBranchOffering(ownerC, usaquen.id(), cejas, null, null, true);
        UUID spaCat = catalog.createCategory(ownerD, d.id(), "Spa", 1).id();
        UUID masaje = catalog.createService(ownerD, d.id(), new NewService(spaCat, "Masaje relajante", null, 60, 0, 10,
                new BigDecimal("110000"), "COP")).id();
        catalog.setBranchOffering(ownerD, salitre.id(), masaje, null, null, true);
        if (payments.serviceDepositsEnabled()) { // ADR-0024: apagado por defecto
            payments.updateDepositPolicy(ownerC, usaquen.id(), 20);
        }

        // Independientes: Laura (Free), Diego (Basic con anticipo 30 %), Sofia (Pro, destacada).
        profiles.upsert(laura, "Laura Libre", "Manicurista a domicilio", "Unas semipermanentes y spa de manos.", true,
                List.of("MANICURE", "PEDICURE"));
        profiles.upsert(diego, "Diego Barber", "Barbero independiente", "Fades y barba en tu casa u oficina.", true,
                List.of("BARBERIA", "CORTE_CABELLO"));
        profiles.upsert(sofia, "Sofia Estilista", "Estilista y maquilladora", "Peinados y maquillaje para eventos.", true,
                List.of("PEINADOS", "MAQUILLAJE", "COLORIMETRIA"));
        contexts.createIndependentWorkspace(laura, "Laura a domicilio", null);
        contexts.createIndependentWorkspace(diego, "Diego Barber movil", null);
        contexts.createIndependentWorkspace(sofia, "Sofia Studio", null);
        UUID manos = independent.create(laura, "Manicure semipermanente", null, 60, new BigDecimal("40000"), "COP").id();
        UUID corteDiego = independent.create(diego, "Corte y barba a domicilio", null, 60, new BigDecimal("50000"), "COP").id();
        UUID peinado = independent.create(sofia, "Peinado para evento", null, 90, new BigDecimal("120000"), "COP").id();
        independent.create(sofia, "Maquillaje social", null, 60, new BigDecimal("90000"), "COP");
        billing.changeProfessionalPlan(diego, "PRO_BASIC", "demo-plan-diego", PayWith.card(null));
        billing.changeProfessionalPlan(sofia, "PRO_PLUS", "demo-plan-sofia", PayWith.card(null));
        if (payments.serviceDepositsEnabled()) {
            payments.updateIndependentDepositPolicy(diego, 30);
        }
        for (int day = 1; day <= 6; day++) {
            if (day <= 5) {
                schedules.createInIndependent(laura, ScheduleKind.AVAILABILITY_RULE,
                        new ScheduleService.ItemRequest(null, day, LocalTime.of(8, 0), LocalTime.of(12, 0), null, null, null, null, null));
            }
            schedules.createInIndependent(diego, ScheduleKind.AVAILABILITY_RULE,
                    new ScheduleService.ItemRequest(null, day, LocalTime.of(13, 0), LocalTime.of(18, 0), null, null, null, null, null));
        }
        schedules.createInIndependent(sofia, ScheduleKind.AVAILABILITY_RULE,
                new ScheduleService.ItemRequest(null, 6, LocalTime.of(14, 0), LocalTime.of(19, 0), null, null, null, null, null));

        // Sofia trabaja tambien en Estetica C con su correo personal: ocupa un cupo de C y su plan Pro sigue siendo suyo.
        engagements.invite(ownerC, c.id(), "indep.pro" + DOMAIN);
        for (var e : engagements.mine(sofia)) {
            engagements.respond(sofia, e.engagementId(), true);
            engagements.assignToBranch(ownerC, e.engagementId(), usaquen.id());
            catalog.setProfessionalService(ownerC, e.engagementId(), limpieza, null, null);
            catalog.setProfessionalService(ownerC, e.engagementId(), cejas, null, null);
        }
        for (int day = 1; day <= 5; day++) {
            weekly(ownerC, usaquen.id(), ScheduleKind.WORK_SHIFT, sofia, day, "09:00", "13:00");
            weekly(ownerC, usaquen.id(), ScheduleKind.AVAILABILITY_RULE, sofia, day, "09:00", "13:00");
        }

        // Cuentas corporativas de Spa D: Marta ya activa (clave demo) y Julian con el enlace pendiente en Mailpit.
        managed.create(ownerD, d.id(), new NewManaged("marta@spa-d.demo.stylemap.local", "Marta Masajista", "Marta",
                "Masajista terapeutica", null, List.of("MASAJES")));
        managed.create(ownerD, d.id(), new NewManaged("julian@spa-d.demo.stylemap.local", "Julian Terapeuta", "Julian",
                "Terapeuta corporal", null, List.of("MASAJES")));
        UUID marta = users.findByEmail("marta@spa-d.demo.stylemap.local").orElseThrow().getId();
        jdbc.sql("update user_account set password_hash = :h where id = :id").param("h", encoder.encode(password))
                .param("id", marta).update();
        jdbc.sql("update account_activation set used_at = now() where user_id = :id and used_at is null and revoked_at is null")
                .param("id", marta).update();
        UUID martaEngagement = jdbc.sql("select id from business_professional where professional_user_id = :u and status = 'ACTIVE'")
                .param("u", marta).query(UUID.class).single();
        engagements.assignToBranch(ownerD, martaEngagement, salitre.id());
        catalog.setProfessionalService(ownerD, martaEngagement, masaje, null, null);
        for (int day = 1; day <= 6; day++) {
            weekly(ownerD, salitre.id(), ScheduleKind.WORK_SHIFT, marta, day, "09:00", "17:00");
            weekly(ownerD, salitre.id(), ScheduleKind.AVAILABILITY_RULE, marta, day, "09:00", "17:00");
        }

        // Citas futuras en el proximo dia habil (lunes a viernes), algunas con anticipo pendiente.
        ZoneId zone = ZoneId.of("America/Bogota");
        LocalDate day = LocalDate.now(zone).plusDays(1);
        while (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) {
            day = day.plusDays(1);
        }
        booking.book(tomas, new BookCommand(usaquen.id(), null, List.of(limpieza), sofia,
                day.atTime(10, 0).atZone(zone).toOffsetDateTime(), false, "Cita demo con anticipo 20 %"));
        booking.book(tomas, new BookCommand(salitre.id(), null, List.of(masaje), marta,
                day.atTime(11, 0).atZone(zone).toOffsetDateTime(), false, "Cita demo en Spa D"));
        booking.book(camila, new BookCommand(null, diego, List.of(corteDiego), diego,
                day.atTime(14, 0).atZone(zone).toOffsetDateTime(), false, "Cita demo a domicilio con anticipo 30 %"));
        booking.book(tomas, new BookCommand(null, laura, List.of(manos), laura,
                day.atTime(9, 0).atZone(zone).toOffsetDateTime(), false, "Cita demo de manicure"));

        // Experiencia laboral: Sofia verificada en Barberia A con resena visible; pendientes para Ana, Bruno y Diana.
        UUID barberia = businessId("Barberia A");
        var claim = work.request(sofia, new NewClaim(barberia, "Colorista", LocalDate.of(2021, 3, 1), LocalDate.of(2023, 12, 31)));
        work.verify(id("duena.a"), barberia, claim.id(), new Decision(null, null, 5,
                "Excelente colorista, muy responsable con los clientes.", null));
        work.visibility(sofia, claim.id(), true, true);
        work.request(diego, new NewClaim(businessId("Salon B"), "Barbero", LocalDate.of(2022, 1, 10), LocalDate.of(2024, 6, 30)));
        work.request(laura, new NewClaim(barberia, "Manicurista", LocalDate.of(2023, 2, 1), null));
        work.request(sofia, new NewClaim(d.id(), "Maquilladora", LocalDate.of(2024, 1, 15), LocalDate.of(2024, 12, 20)));
        log.warn("Datos DEMO del escenario de pruebas creados (Estetica C, Spa D, independientes, corporativos, citas).");
    }

    /**
     * Precios de PRUEBA solo en local (la migracion los deja sin definir). Solo llena los que siguen vacios, asi que
     * nunca pisa lo que la plataforma ya configuro en Plataforma > Planes.
     */
    private void seedPlanTestPrices() {
        Object[][] prices = {{"BASIC", 49900}, {"PRO", 89900}, {"BUSINESS", 179900}, {"PRO_BASIC", 19900}, {"PRO_PLUS", 34900}};
        int n = 0;
        for (Object[] p : prices) {
            n += jdbc.sql("update plan set monthly_price = :v, updated_at = now() where code = :c and monthly_price is null")
                    .param("v", new BigDecimal(p[1].toString())).param("c", p[0]).update();
        }
        if (n > 0) {
            log.warn("Datos DEMO: {} planes con precio de PRUEBA local (editables en Plataforma > Planes).", n);
        }
    }

    private void seedPhase2() {
        if (users.existsByEmail("duena.a" + DOMAIN)) {
            return;
        }
        auth.register("duena.a" + DOMAIN, password, "Ana Duena (Barberia A)");
        auth.register("dueno.b" + DOMAIN, password, "Bruno Dueno (Salon B)");
        auth.register("admin.sede" + DOMAIN, password, "Carla Admin Sede A-Centro");
        auth.register("profesional" + DOMAIN, password, "Pablo Profesional");
        auth.register("cliente" + DOMAIN, password, "Camila Cliente");

        UUID ownerA = id("duena.a");
        UUID ownerB = id("dueno.b");
        BusinessView a = orgs.createBusiness(ownerA, "Barberia A", null, null, null);
        BranchView aCentro = orgs.createBranch(ownerA, a.id(), new NewBranch("Centro", "Cra 7 # 12-34", "Bogota", null, null, true, true));
        orgs.createBranch(ownerA, a.id(), new NewBranch("Norte", "Cl 140 # 15-20", "Bogota", null, null, true, false));
        orgs.assignBranchStaff(ownerA, aCentro.id(), "admin.sede" + DOMAIN, Role.BRANCH_ADMIN);
        BusinessView b = orgs.createBusiness(ownerB, "Salon B", null, null, null);
        orgs.createBranch(ownerB, b.id(), new NewBranch("Chapinero", "Cl 60 # 9-10", "Bogota", null, null, true, false));
        contexts.createIndependentWorkspace(id("profesional"), "Pablo a domicilio", null);
        log.warn("Datos DEMO (fase 2) creados: usuarios *{}. Solo para desarrollo local.", DOMAIN);
    }

    /** Perfil del profesional, catalogos de A y B y el mismo profesional vinculado a A y a B (privacidad visible). */
    private void seedPhase3() {
        UUID pro = id("profesional");
        if (jdbc.sql("select exists(select 1 from professional_profile where user_id = :u)").param("u", pro)
                .query(Boolean.class).single()) {
            return;
        }
        UUID ownerA = id("duena.a");
        UUID ownerB = id("dueno.b");
        UUID bizA = businessId("Barberia A");
        UUID bizB = businessId("Salon B");
        UUID centro = branchId(bizA, "Centro");
        UUID chapinero = branchId(bizB, "Chapinero");

        profiles.upsert(pro, "Pablo Barbero", "Barbero y colorista", "Cortes clasicos, fades y color.", true,
                List.of("BARBERIA", "CORTE_CABELLO", "COLORIMETRIA"));
        independent.create(pro, "Corte a domicilio", "Incluye lavado", 60, new BigDecimal("45000"), "COP");

        UUID cabelloA = catalog.createCategory(ownerA, bizA, "Cabello", 1).id();
        UUID barbaA = catalog.createCategory(ownerA, bizA, "Barba", 2).id();
        UUID corteA = catalog.createService(ownerA, bizA, new NewService(cabelloA, "Corte clasico", null, 30, 0, 5,
                new BigDecimal("25000"), "COP")).id();
        UUID fadeA = catalog.createService(ownerA, bizA, new NewService(cabelloA, "Fade", null, 40, 0, 5,
                new BigDecimal("30000"), "COP")).id();
        UUID barbaSvc = catalog.createService(ownerA, bizA, new NewService(barbaA, "Perfilado de barba", null, 20, 0, 5,
                new BigDecimal("15000"), "COP")).id();
        catalog.setBranchOffering(ownerA, centro, corteA, null, null, true);
        catalog.setBranchOffering(ownerA, centro, fadeA, new BigDecimal("32000"), null, true);
        catalog.setBranchOffering(ownerA, centro, barbaSvc, null, null, true);

        UUID colorB = catalog.createCategory(ownerB, bizB, "Color", 1).id();
        UUID tinteB = catalog.createService(ownerB, bizB, new NewService(colorB, "Tinte completo", null, 120, 0, 10,
                new BigDecimal("120000"), "COP")).id();
        catalog.setBranchOffering(ownerB, chapinero, tinteB, null, null, true);

        String proEmail = "profesional" + DOMAIN;
        engagements.invite(ownerA, bizA, proEmail);
        engagements.invite(ownerB, bizB, proEmail);
        for (var e : engagements.mine(pro)) {
            engagements.respond(pro, e.engagementId(), true);
            boolean isA = e.businessId().equals(bizA);
            engagements.assignToBranch(isA ? ownerA : ownerB, e.engagementId(), isA ? centro : chapinero);
            if (isA) {
                catalog.setProfessionalService(ownerA, e.engagementId(), corteA, null, null);
                catalog.setProfessionalService(ownerA, e.engagementId(), fadeA, new BigDecimal("35000"), null);
            } else {
                catalog.setProfessionalService(ownerB, e.engagementId(), tinteB, null, null);
            }
        }
        log.warn("Datos DEMO (fase 3) creados: catalogos de Barberia A y Salon B y profesional vinculado a ambos.");
    }

    /**
     * Agenda demo del mismo profesional en tres contextos, con un cruce real entre A y B (lunes a viernes 10-11):
     * es valido, nadie lo bloquea y solo el profesional lo ve como advertencia en su vista privada.
     */
    private void seedPhase4() {
        UUID pro = id("profesional");
        if (jdbc.sql("select exists(select 1 from work_shift where professional_user_id = :u)").param("u", pro)
                .query(Boolean.class).single()) {
            return;
        }
        UUID ownerA = id("duena.a");
        UUID ownerB = id("dueno.b");
        UUID centro = branchId(businessId("Barberia A"), "Centro");
        UUID chapinero = branchId(businessId("Salon B"), "Chapinero");
        for (int day = 1; day <= 6; day++) {
            weekly(ownerA, centro, ScheduleKind.WORK_SHIFT, pro, day, "07:00", "11:00");
            weekly(ownerA, centro, ScheduleKind.AVAILABILITY_RULE, pro, day, "07:00", "11:00");
        }
        for (int day = 1; day <= 5; day++) {
            weekly(ownerB, chapinero, ScheduleKind.WORK_SHIFT, pro, day, "10:00", "17:00");
            weekly(ownerB, chapinero, ScheduleKind.AVAILABILITY_RULE, pro, day, "10:00", "16:00");
        }
        schedules.createInIndependent(pro, ScheduleKind.AVAILABILITY_RULE,
                new ItemRequest(null, 6, LocalTime.of(14, 0), LocalTime.of(18, 0), null, null, null, null, null));
        log.warn("Datos DEMO (fase 4) creados: jornadas y disponibilidad de Pablo en Centro, Chapinero y su espacio propio.");
    }

    /** Una cita confirmada de Camila con Pablo en Centro el proximo dia laborable a las 08:00 (hora de Bogota). */
    private void seedPhase5() {
        UUID customer = id("cliente");
        if (jdbc.sql("select exists(select 1 from appointment where customer_user_id = :u)").param("u", customer)
                .query(Boolean.class).single()) {
            return;
        }
        UUID centro = branchId(businessId("Barberia A"), "Centro");
        UUID corte = jdbc.sql("select id from service where business_id = :b and name = 'Corte clasico'")
                .param("b", businessId("Barberia A")).query(UUID.class).single();
        ZoneId zone = ZoneId.of("America/Bogota");
        LocalDate day = LocalDate.now(zone).plusDays(1);
        if (day.getDayOfWeek() == DayOfWeek.SUNDAY) {
            day = day.plusDays(1);
        }
        booking.book(customer, new BookCommand(centro, null, List.of(corte), id("profesional"),
                day.atTime(8, 0).atZone(zone).toOffsetDateTime(), false, "Cita demo"));
        log.warn("Datos DEMO (fase 5) creados: cita de Camila con Pablo en Centro el {} a las 08:00.", day);
    }

    /** Fila virtual habilitada en Centro (compartida) y Chapinero (por profesional). Idempotente. */
    private void seedPhase6() {
        UUID centro = branchId(businessId("Barberia A"), "Centro");
        UUID chapinero = branchId(businessId("Salon B"), "Chapinero");
        int n = jdbc.sql("update branch set queue_enabled = true where id in (:ids) and not queue_enabled")
                .param("ids", List.of(centro, chapinero)).update();
        if (n == 0) {
            return;
        }
        for (UUID[] b : new UUID[][] {{centro, null}, {chapinero, chapinero}}) {
            jdbc.sql("""
                    insert into queue (id, operating_context_id, tenant_id, branch_id, strategy)
                    select :id, c.id, br.tenant_id, br.id, :strategy from branch br
                    join operating_context c on c.branch_id = br.id and c.type = 'BUSINESS_BRANCH'
                    where br.id = :b on conflict do nothing
                    """).param("id", UUID.randomUUID()).param("b", b[0])
                    .param("strategy", b[1] == null ? "SHARED" : "PER_PROFESSIONAL").update();
        }
        log.warn("Datos DEMO (fase 6): fila habilitada en Centro (compartida) y Chapinero (por profesional).");
    }

    /**
     * Fase 7: coordenadas de las sedes demo (para buscar por distancia) y un moderador de plataforma local.
     * Idempotente. El moderador solo existe con el perfil local; su clave es la clave demo.
     */
    private void seedPhase7() {
        if (users.existsByEmail("moderador" + DOMAIN)) {
            return;
        }
        auth.register("moderador" + DOMAIN, password, "Mora Moderadora (Plataforma)");
        jdbc.sql("""
                insert into user_role_assignment (id, user_id, role_code, scope_type)
                select :id, u.id, 'PLATFORM_ADMIN', 'PLATFORM' from user_account u where u.email = :e
                """).param("id", UUID.randomUUID()).param("e", "moderador" + DOMAIN).update();
        UUID barberia = businessId("Barberia A");
        UUID salon = businessId("Salon B");
        Object[][] coords = {{branchId(barberia, "Centro"), 4.6020, -74.0721}, {branchId(barberia, "Norte"), 4.7210, -74.0450},
                {branchId(salon, "Chapinero"), 4.6486, -74.0628}};
        for (Object[] c : coords) {
            jdbc.sql("update branch set latitude = :lat, longitude = :lng where id = :id and latitude is null")
                    .param("lat", c[1]).param("lng", c[2]).param("id", c[0]).update();
        }
        log.warn("Datos DEMO (fase 7): moderador de plataforma {} y coordenadas de sedes.", "moderador" + DOMAIN);
    }

    private void weekly(UUID actor, UUID branch, ScheduleKind kind, UUID pro, int weekday, String start, String end) {
        schedules.createInBranch(actor, branch, kind, new ItemRequest(pro, weekday, LocalTime.parse(start),
                LocalTime.parse(end), null, null, null, null, null));
    }

    private UUID id(String local) {
        return users.findByEmail(local + DOMAIN).orElseThrow().getId();
    }

    private UUID businessId(String name) {
        return jdbc.sql("select id from business where name = :n order by created_at limit 1").param("n", name)
                .query(UUID.class).single();
    }

    private UUID branchId(UUID businessId, String name) {
        return jdbc.sql("select id from branch where business_id = :b and name = :n").param("b", businessId).param("n", name)
                .query(UUID.class).single();
    }
}
