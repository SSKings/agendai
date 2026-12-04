package com.sskings.agendai.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import jakarta.persistence.Entity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.repository.Repository;
import org.springframework.web.bind.annotation.RestController;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.lang.conditions.ArchPredicates.are;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

/** Fronteiras entre módulos (ADR-001), verificadas a cada build. */
class ArchitectureTest {

    static final JavaClasses APP = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.sskings.agendai");

    @Test
    @DisplayName("security não depende de auth: a sessão do token chega pela interface JwtAuthFilter.SessionCheck (3.5h1)")
    void securityDoesNotDependOnAuth() {
        noClasses().that().resideInAPackage("..security..")
                .should().dependOnClassesThat().resideInAPackage("..auth..")
                .check(APP);
    }

    @Test
    @DisplayName("Controllers não falam com repositórios: tudo passa por um serviço (onde ficam as regras e o guard)")
    void controllersUseServices() {
        noClasses().that().areAnnotatedWith(RestController.class)
                .should().dependOnClassesThat(are(assignableTo(Repository.class)))
                .check(APP);
    }

    @Test
    @DisplayName("Entidades JPA nunca saem pela API: as rotas devolvem DTOs")
    void noEntitiesInApi() {
        noMethods().that().areDeclaredInClassesThat().areAnnotatedWith(RestController.class)
                .should().haveRawReturnType(com.tngtech.archunit.base.DescribedPredicate.describe("an @Entity",
                        c -> c.isAnnotatedWith(Entity.class)))
                .check(APP);
    }

    @Test
    @DisplayName("Repositórios do estabelecimento só são usados dentro do módulo tenant (o guard de acesso fica lá)")
    void tenantRepositoriesStayInModule() {
        classes().that().areAssignableTo(Repository.class).and().resideInAPackage("..tenant..")
                .should().onlyBeAccessed().byClassesThat().resideInAPackage("..tenant..")
                .check(APP);
    }

    @Test
    @DisplayName("Repositórios e entidades não são públicos (o compilador barra o uso fora do módulo); exceções antigas: user e tenant")
    void moduleInternalsArePackagePrivate() {
        classes().that().resideOutsideOfPackages("..user..", "..tenant..")
                .and(assignableTo(Repository.class).or(com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates
                        .annotatedWith(jakarta.persistence.Entity.class)))
                .should().notBePublic()
                .check(APP);
    }

    @Test
    @DisplayName("Agenda, catálogo e estabelecimento não dependem dos agendamentos: booking usa os outros, nunca o contrário (ADR-008)")
    void scheduleDoesNotDependOnBooking() {
        noClasses().that().resideInAnyPackage("..schedule..", "..catalog..", "..tenant..")
                .should().dependOnClassesThat().resideInAPackage("..booking..")
                .check(APP);
    }

    @Test
    @DisplayName("O estabelecimento (tenant) não depende do catálogo: por isso o convite mora no catálogo (ADR-010)")
    void tenantDoesNotDependOnCatalog() {
        noClasses().that().resideInAPackage("..tenant..")
                .should().dependOnClassesThat().resideInAPackage("..catalog..")
                .check(APP);
    }

    @Test
    @DisplayName("Os métodos da página pública (sem guard próprio) só são chamados pela página pública; o guard público também")
    void publicEntryPoints() {
        noClasses().that().resideOutsideOfPackages("..publicbooking..")
                .should().callMethod(com.sskings.agendai.catalog.CatalogService.class, "activeServices", java.util.UUID.class)
                .orShould().callMethod(com.sskings.agendai.catalog.CatalogService.class, "activeProfessionalsFor", java.util.UUID.class, java.util.UUID.class)
                .orShould().callMethod(com.sskings.agendai.tenant.PublicAccess.class, "enter", String.class)
                .check(APP);
        // agendar pela página (sem guard próprio): só a página pública chama
        noClasses().that().resideOutsideOfPackages("..publicbooking..", "..booking..")
                .should().callMethodWhere(com.tngtech.archunit.core.domain.JavaCall.Predicates.target(
                        com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner(
                                com.tngtech.archunit.core.domain.JavaClass.Predicates.type(com.sskings.agendai.booking.BookingService.class)))
                        .and(com.tngtech.archunit.core.domain.JavaCall.Predicates.target(
                                com.tngtech.archunit.core.domain.properties.HasName.Predicates.nameMatching("createPending|confirm|abandon|lookup|cancelByClient|rescheduleByClient"))))
                .check(APP);
        noClasses().that().resideOutsideOfPackages("..publicbooking..", "..schedule..")
                .should().callMethod(com.sskings.agendai.schedule.ScheduleService.class, "slots", java.util.UUID.class, java.util.UUID.class,
                        java.util.UUID.class, java.time.LocalDate.class)
                .check(APP);
    }

    @Test
    @DisplayName("Repositório de usuários só é usado pelos módulos de usuário, autenticação e segurança")
    void userRepositoryUsage() {
        classes().that().areAssignableTo(Repository.class).and().resideInAPackage("..user..")
                .should().onlyBeAccessed().byClassesThat().resideInAnyPackage("..user..", "..auth..", "..security..", "..config..")
                .check(APP);
    }

    @Test
    @DisplayName("O pacote db é infraestrutura: não depende de nenhum módulo")
    void dbIsInfrastructure() {
        noClasses().that().resideInAPackage("..db..")
                .should().dependOnClassesThat().resideInAnyPackage("..booking..", "..publicbooking..", "..catalog..", "..schedule..",
                        "..notification..", "..auth..", "..user..")
                .because("o pacote db é infraestrutura compartilhada (sessão do banco, RLS, trava entre instâncias)")
                .check(APP);
    }

    @Test
    @DisplayName("Lembrete no outbox só pelo job de lembretes (booking): fora do worker a função nem é executável")
    void remindersOnlyFromBooking() {
        noClasses().that().resideOutsideOfPackages("..booking..", "..notification..")
                .should().callMethod(com.sskings.agendai.notification.Outbox.class, "reminderFromJob",
                        java.util.UUID.class, String.class, String.class, String.class)
                .check(APP);
    }

    @Test
    @DisplayName("RabbitMQ só pelo módulo de notificação: os outros mandam eventos pelo outbox, na transação (ADR-003)")
    void messagingOnlyThroughOutbox() {
        noClasses().that().resideOutsideOfPackages("..notification..")
                .should().dependOnClassesThat().resideInAPackage("org.springframework.amqp..")
                .check(APP);
        noClasses().that().resideInAPackage("..notification..")
                .should().dependOnClassesThat().resideInAnyPackage("..booking..", "..publicbooking..", "..catalog..", "..schedule..")
                .check(APP);
    }

    @Test
    @DisplayName("E-mail fora do outbox (fila em memória, ADR-013) só para a conta da equipe: avisos a clientes vão pelo outbox")
    void accountMailOnlyForAccounts() {
        classes().that().haveFullyQualifiedName(com.sskings.agendai.notification.AccountMail.class.getName())
                .should().onlyBeAccessed().byClassesThat().resideInAnyPackage("..auth..", "..notification..")
                .check(APP);
    }
}
