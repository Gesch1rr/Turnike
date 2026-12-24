package com.bilet.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.Locale;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

public class ArchitectureTest {

    private static final String ROOT = "com.bilet";
    private static JavaClasses productionClasses;

    @BeforeAll
    static void importProductionClasses() {
        productionClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(ROOT);
    }

    @Test
    void internal_packages_encapsulated_and_non_public() {
        ArchitectureRules.internalPackageEncapsulation(ROOT).check(productionClasses);
        ArchitectureRules.internalClassesNotPublic(ROOT).check(productionClasses);
    }

    @Test
    void module_dependencies_follow_direction_and_have_no_cycles() {
        ArchitectureRules.moduleDependencies(ROOT).check(productionClasses);
        ArchitectureRules.noModuleCycles(ROOT).check(productionClasses);
    }

    @Test
    void GEN_01_no_locale_unaware_case_conversion() {
        CodingRules.noLocaleUnawareCaseConversion().check(productionClasses);
        if ("tr".equals(Locale.getDefault().getLanguage())) {
            assertThat("ID".toLowerCase()).isEqualTo("\u0131d");
        }
    }

    @Test
    void GEN_02b_no_local_date_time_or_instant_now() {
        CodingRules.noLocalDateTime().check(productionClasses);
        CodingRules.noInstantNowOutsideClockBean().check(productionClasses);
    }

    @Test
    void sql_forbids_for_update_and_foreign_tables() {
        CodingRules.noForUpdateInSql().check(productionClasses);
        CodingRules.noForeignTableInSql(ROOT).check(productionClasses);
    }

    @Test
    void ticketing_forbids_weak_random_and_webhook_uses_constant_time_compare() {
        CodingRules.noWeakRandomInTicketing(ROOT).check(productionClasses);
        CodingRules.webhookSignatureUsesConstantTimeComparison(ROOT).check(productionClasses);
    }

    @Test
    void api_write_methods_require_mandatory_propagation() {
        ArchitectureRules.apiWriteMethodsRequireMandatoryPropagation().check(productionClasses);
    }
}
