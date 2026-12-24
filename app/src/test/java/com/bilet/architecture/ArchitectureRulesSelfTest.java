package com.bilet.architecture;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.architecture.violations.cyclea.CycleA;
import com.bilet.architecture.violations.cycleb.CycleB;
import com.bilet.architecture.violations.order.internal.PublicInternalViolation;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.util.List;
import org.junit.jupiter.api.Test;

class ArchitectureRulesSelfTest {

    private static final String VROOT = "com.bilet.architecture.violations";
    private final ClassFileImporter importer = new ClassFileImporter();

    @Test
    void catches_public_internal_class() {
        JavaClasses classes = importer.importClasses(PublicInternalViolation.class);
        assertThatThrownBy(() -> ArchitectureRules.internalClassesNotPublic(VROOT).check(classes))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void catches_cross_module_internal_access() {
        JavaClasses classes = importer.importClasses(
                PublicInternalViolation.class,
                load(VROOT + ".catalog.internal.CrossModuleInternalAccessViolation"));
        assertThatThrownBy(() -> ArchitectureRules.internalPackageEncapsulation(VROOT).check(classes))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void catches_disallowed_module_dependency() {
        JavaClasses classes = importer.importClasses(
                load(VROOT + ".inventory.internal.ForbiddenDependencyViolation"));
        assertThatThrownBy(() -> ArchitectureRules.moduleDependencies(VROOT).check(classes))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void catches_module_cycle() {
        JavaClasses classes = importer.importClasses(CycleA.class, CycleB.class);
        assertThatThrownBy(() -> ArchitectureRules.noModuleCycles(VROOT).check(classes))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void catches_time_and_locale_violations_and_allows_clock_bean() {
        String base = VROOT + ".common.internal.TimeAndLocaleViolations$";
        assertThatThrownBy(() -> CodingRules.noLocalDateTime()
                .check(importer.importClasses(load(base + "LocalDateTimeViolation"))))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> CodingRules.noInstantNowOutsideClockBean()
                .check(importer.importClasses(load(base + "InstantNowViolation"))))
                .isInstanceOf(AssertionError.class);
        CodingRules.noInstantNowOutsideClockBean()
                .check(importer.importClasses(load(base + "AllowedClockBeanFactory")));
        assertThatThrownBy(() -> CodingRules.noLocaleUnawareCaseConversion()
                .check(importer.importClasses(load(base + "LowerCaseViolation"))))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> CodingRules.noLocaleUnawareCaseConversion()
                .check(importer.importClasses(load(base + "UpperCaseViolation"))))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void catches_for_update_and_foreign_table_sql() {
        assertThatThrownBy(() -> CodingRules.noForUpdateInSql()
                .check(importer.importClasses(load(VROOT + ".order.internal.ForUpdateSqlViolation"))))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> CodingRules.noForeignTableInSql(VROOT)
                .check(importer.importClasses(load(VROOT + ".inventory.internal.ForeignTableSqlViolation"))))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void catches_weak_random_in_ticketing_and_allows_secure_random() {
        String base = VROOT + ".ticketing.internal.RandomViolations$";
        assertThatThrownBy(() -> CodingRules.noWeakRandomInTicketing(VROOT)
                .check(importer.importClasses(load(base + "UtilRandomViolation"))))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> CodingRules.noWeakRandomInTicketing(VROOT)
                .check(importer.importClasses(load(base + "ThreadLocalRandomViolation"))))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> CodingRules.noWeakRandomInTicketing(VROOT)
                .check(importer.importClasses(load(base + "MathRandomViolation"))))
                .isInstanceOf(AssertionError.class);
        CodingRules.noWeakRandomInTicketing(VROOT)
                .check(importer.importClasses(load(base + "AllowedSecureRandom")));
    }

    @Test
    void catches_non_constant_time_webhook_signature_and_allows_message_digest_is_equal() {
        String base = VROOT + ".payment.internal.WebhookSignatureViolations$";
        assertThatThrownBy(() -> CodingRules.webhookSignatureUsesConstantTimeComparison(VROOT)
                .check(importer.importClasses(load(base + "NonConstantTimeVerifier"))))
                .isInstanceOf(AssertionError.class);
        CodingRules.webhookSignatureUsesConstantTimeComparison(VROOT)
                .check(importer.importClasses(load(base + "ConstantTimeVerifier")));
    }

    @Test
    void catches_missing_mandatory_propagation_and_allows_valid_implementation() {
        String base = VROOT + ".messaging.internal.MandatoryPropagationViolations$";
        assertThatThrownBy(() -> ArchitectureRules.apiWriteMethodsRequireMandatoryPropagation()
                .check(importer.importClasses(load(base + "MissingMandatoryOutbox"))))
                .isInstanceOf(AssertionError.class);
        ArchitectureRules.apiWriteMethodsRequireMandatoryPropagation()
                .check(importer.importClasses(load(base + "ValidMandatoryOutbox")));
    }

    @Test
    void empty_packages_do_not_fail_any_rule() {
        JavaClasses empty = importer.importClasses(List.of());
        ArchitectureRules.internalPackageEncapsulation(VROOT).check(empty);
        ArchitectureRules.internalClassesNotPublic(VROOT).check(empty);
        ArchitectureRules.moduleDependencies(VROOT).check(empty);
        ArchitectureRules.noModuleCycles(VROOT).check(empty);
        CodingRules.noLocalDateTime().check(empty);
        CodingRules.noInstantNowOutsideClockBean().check(empty);
        CodingRules.noLocaleUnawareCaseConversion().check(empty);
        CodingRules.noForUpdateInSql().check(empty);
        CodingRules.noForeignTableInSql(VROOT).check(empty);
        CodingRules.noWeakRandomInTicketing(VROOT).check(empty);
        CodingRules.webhookSignatureUsesConstantTimeComparison(VROOT).check(empty);
        ArchitectureRules.apiWriteMethodsRequireMandatoryPropagation().check(empty);
    }

    private static Class<?> load(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
