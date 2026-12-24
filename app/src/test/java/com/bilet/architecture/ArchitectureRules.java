package com.bilet.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.context.annotation.Fallback;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

final class ArchitectureRules {

    static final Map<String, Set<String>> ALLOWED_DEPENDENCIES = Map.of(
            "common", Set.of(),
            "messaging", Set.of("common"),
            "identity", Set.of("common"),
            "catalog", Set.of("common", "messaging"),
            "inventory", Set.of("common", "catalog"),
            "ticketing", Set.of("common", "catalog"),
            "order", Set.of("common", "messaging", "catalog", "inventory", "ticketing"),
            "payment", Set.of("common", "messaging", "order"),
            "notification", Set.of("common", "messaging", "identity", "catalog", "order", "ticketing", "payment")
    );

    static final Map<String, Set<String>> MANDATORY_API_METHODS = Map.of(
            "com.bilet.messaging.api.Outbox", Set.of("append"),
            "com.bilet.messaging.api.ProcessedMessages", Set.of("markIfNew"),
            "com.bilet.catalog.api.CatalogApi", Set.of("lockDraft"),
            "com.bilet.inventory.api.InventoryApi", Set.of("lockHold", "bindToOrder", "markSold", "releaseHeld", "releaseSold"),
            "com.bilet.ticketing.api.TicketingApi", Set.of("issue", "voidForUser", "voidForEvent"),
            "com.bilet.order.api.OrderPaymentApi", Set.of("lock", "requirePayable", "confirm", "closeForSeatConflict", "expire", "markRefunded")
    );

    private ArchitectureRules() {}

    static ArchRule internalPackageEncapsulation(String rootPkg) {
        return classes().that().resideInAPackage(rootPkg + "..internal..")
                .should(new ArchCondition<>("only be accessed by their own module") {
                    @Override
                    public void check(JavaClass target, ConditionEvents events) {
                        String targetModule = moduleOf(target.getPackageName(), rootPkg);
                        if (targetModule == null) {
                            return;
                        }
                        for (var access : target.getAccessesToSelf()) {
                            String originModule = moduleOf(access.getOriginOwner().getPackageName(), rootPkg);
                            if (!targetModule.equals(originModule)) {
                                events.add(SimpleConditionEvent.violated(access,
                                        access.getOriginOwner().getName() + " accesses internal class " + target.getName()));
                            }
                        }
                    }
                })
                .allowEmptyShould(true);
    }

    static ArchRule internalClassesNotPublic(String rootPkg) {
        return classes().that().resideInAPackage(rootPkg + "..internal..")
                .and().areTopLevelClasses()
                .should().notBePublic()
                .allowEmptyShould(true);
    }

    static ArchRule moduleDependencies(String rootPkg) {
        return classes().that().resideInAPackage(rootPkg + "..")
                .should(new ArchCondition<>("respect module dependency table") {
                    @Override
                    public void check(JavaClass origin, ConditionEvents events) {
                        String originModule = moduleOf(origin.getPackageName(), rootPkg);
                        if (originModule == null || !ALLOWED_DEPENDENCIES.containsKey(originModule)) {
                            return;
                        }
                        Set<String> allowed = ALLOWED_DEPENDENCIES.get(originModule);
                        for (var dep : origin.getDirectDependenciesFromSelf()) {
                            JavaClass target = dep.getTargetClass();
                            String targetModule = moduleOf(target.getPackageName(), rootPkg);
                            if (targetModule == null) {
                                targetModule = moduleOf(target.getPackageName(), "com.bilet");
                            }
                            if ("bootstrap".equals(targetModule)) {
                                events.add(SimpleConditionEvent.violated(dep,
                                        origin.getName() + " depends on bootstrap via " + target.getName()));
                                continue;
                            }
                            if (targetModule == null || targetModule.equals(originModule)) {
                                continue;
                            }
                            if (!allowed.contains(targetModule)) {
                                events.add(SimpleConditionEvent.violated(dep,
                                        origin.getName() + " (" + originModule + ") depends on disallowed module "
                                                + targetModule + " via " + target.getName()));
                            }
                        }
                    }
                })
                .allowEmptyShould(true);
    }

    static ArchRule noModuleCycles(String rootPkg) {
        return slices().matching(rootPkg + ".(*)..")
                .should().beFreeOfCycles()
                .allowEmptyShould(true);
    }

    static ArchRule apiWriteMethodsRequireMandatoryPropagation() {
        return classes().should(new ArchCondition<>("annotate writing api methods with Propagation.MANDATORY") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                if (item.isInterface() || item.getModifiers().contains(JavaModifier.ABSTRACT)
                        || item.isAnnotatedWith(Fallback.class)) {
                    return;
                }
                boolean classMandatory = hasMandatoryTransactional(item.tryGetAnnotationOfType(Transactional.class));
                for (JavaClass iface : item.getAllRawInterfaces()) {
                    Set<String> required = MANDATORY_API_METHODS.get(iface.getName());
                    if (required == null) {
                        continue;
                    }
                    for (JavaMethod method : item.getMethods()) {
                        if (required.contains(method.getName())
                                && !method.getModifiers().contains(JavaModifier.SYNTHETIC)
                                && !classMandatory
                                && !hasMandatoryTransactional(method.tryGetAnnotationOfType(Transactional.class))) {
                            events.add(SimpleConditionEvent.violated(method,
                                    method.getFullName() + " must declare @Transactional(propagation = Propagation.MANDATORY)"));
                        }
                    }
                }
            }
        }).allowEmptyShould(true);
    }

    static String moduleOf(String packageName, String rootPkg) {
        String prefix = rootPkg + ".";
        if (!packageName.startsWith(prefix)) {
            return null;
        }
        String rest = packageName.substring(prefix.length());
        int dot = rest.indexOf('.');
        String module = dot < 0 ? rest : rest.substring(0, dot);
        return List.of("architecture", "support", "e2e").contains(module) ? null : module;
    }

    private static boolean hasMandatoryTransactional(Optional<Transactional> annotation) {
        return annotation.map(tx -> tx.propagation() == Propagation.MANDATORY).orElse(false);
    }
}
