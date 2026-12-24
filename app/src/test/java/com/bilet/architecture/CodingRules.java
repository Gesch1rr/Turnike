package com.bilet.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import javax.crypto.Mac;
import org.springframework.context.annotation.Bean;

final class CodingRules {

    private CodingRules() {}

    static ArchRule noLocalDateTime() {
        return noClasses().should().dependOnClassesThat().areAssignableTo(LocalDateTime.class)
                .allowEmptyShould(true);
    }

    static ArchRule noInstantNowOutsideClockBean() {
        return classes().should(new ArchCondition<>("not call Instant.now() outside Clock @Bean factory") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                if (providesClockBean(item)) {
                    return;
                }
                for (JavaCall<?> call : item.getCodeUnitCallsFromSelf()) {
                    if (call.getTargetOwner().isEquivalentTo(Instant.class)
                            && "now".equals(call.getTarget().getName())) {
                        events.add(SimpleConditionEvent.violated(call,
                                item.getName() + " calls Instant.now() at " + call.getSourceCodeLocation()));
                    }
                }
            }
        }).allowEmptyShould(true);
    }

    static ArchRule noLocaleUnawareCaseConversion() {
        return classes().should(new ArchCondition<>("not call parameterless toLowerCase() or toUpperCase()") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                for (JavaCall<?> call : item.getCodeUnitCallsFromSelf()) {
                    if (call.getTargetOwner().isEquivalentTo(String.class)
                            && call.getTarget().getRawParameterTypes().isEmpty()
                            && ("toLowerCase".equals(call.getTarget().getName())
                                    || "toUpperCase".equals(call.getTarget().getName()))) {
                        events.add(SimpleConditionEvent.violated(call,
                                item.getName() + " calls String." + call.getTarget().getName() + "() without Locale"));
                    }
                }
            }
        }).allowEmptyShould(true);
    }

    static ArchRule noForUpdateInSql() {
        return classes().should(new ArchCondition<>("not contain FOR UPDATE in SQL") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                for (String value : SqlConstantInspector.stringConstants(item)) {
                    if (SqlConstantInspector.containsForUpdate(value)) {
                        events.add(SimpleConditionEvent.violated(item,
                                item.getName() + " contains FOR UPDATE in SQL literal"));
                    }
                }
            }
        }).allowEmptyShould(true);
    }

    static ArchRule noForeignTableInSql(String rootPkg) {
        return classes().should(new ArchCondition<>("not reference another module's table in SQL") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                String module = ArchitectureRules.moduleOf(item.getPackageName(), rootPkg);
                if (module == null || !ArchitectureRules.ALLOWED_DEPENDENCIES.containsKey(module)) {
                    return;
                }
                for (String value : SqlConstantInspector.stringConstants(item)) {
                    for (String table : SqlConstantInspector.referencedTables(value)) {
                        String owner = SqlConstantInspector.TABLE_OWNER.get(table);
                        if (owner != null && !owner.equals(module)) {
                            events.add(SimpleConditionEvent.violated(item,
                                    item.getName() + " (" + module + ") references table '" + table + "' owned by " + owner));
                        }
                    }
                }
            }
        }).allowEmptyShould(true);
    }

    static ArchRule noWeakRandomInTicketing(String rootPkg) {
        return classes().that().resideInAPackage(rootPkg + ".ticketing..")
                .should(new ArchCondition<>("not use java.util.Random, ThreadLocalRandom, or Math.random") {
                    @Override
                    public void check(JavaClass item, ConditionEvents events) {
                        for (JavaCall<?> call : item.getCodeUnitCallsFromSelf()) {
                            JavaClass owner = call.getTargetOwner();
                            if (owner.isEquivalentTo(Random.class)
                                    || owner.isEquivalentTo(ThreadLocalRandom.class)
                                    || (owner.isEquivalentTo(Math.class) && "random".equals(call.getTarget().getName()))) {
                                events.add(SimpleConditionEvent.violated(call,
                                        item.getName() + " uses weak randomness: " + call.getTarget().getFullName()));
                            }
                        }
                    }
                })
                .allowEmptyShould(true);
    }

    static ArchRule webhookSignatureUsesConstantTimeComparison(String rootPkg) {
        return classes().that().resideInAPackage(rootPkg + ".payment..")
                .should(new ArchCondition<>("verify webhook signatures with MessageDigest.isEqual") {
                    @Override
                    public void check(JavaClass item, ConditionEvents events) {
                        boolean usesMac = item.getCodeUnitCallsFromSelf().stream()
                                .anyMatch(c -> c.getTargetOwner().isEquivalentTo(Mac.class));
                        if (!usesMac) {
                            return;
                        }
                        boolean usesIsEqual = item.getCodeUnitCallsFromSelf().stream()
                                .anyMatch(c -> c.getTargetOwner().isEquivalentTo(MessageDigest.class)
                                        && "isEqual".equals(c.getTarget().getName()));
                        if (!usesIsEqual) {
                            events.add(SimpleConditionEvent.violated(item,
                                    item.getName() + " computes HMAC without MessageDigest.isEqual"));
                        }
                    }
                })
                .allowEmptyShould(true);
    }

    private static boolean providesClockBean(JavaClass item) {
        for (JavaMethod method : item.getMethods()) {
            if (method.isAnnotatedWith(Bean.class) && method.getRawReturnType().isAssignableTo(Clock.class)) {
                return true;
            }
        }
        return false;
    }
}
