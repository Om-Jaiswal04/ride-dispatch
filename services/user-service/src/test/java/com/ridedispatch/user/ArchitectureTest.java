package com.ridedispatch.user;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/** Hexagonal boundaries, enforced (PLAN.md §12). */
class ArchitectureTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.ridedispatch.user");

    @Test
    void domainIsFrameworkFree() {
        classes().that().resideInAPackage("..user.domain..")
                .should().onlyDependOnClassesThat().resideInAnyPackage(
                        "..user.domain..", "com.ridedispatch.common.domain..", "java..", "org.jspecify..")
                .check(CLASSES);
    }

    @Test
    void applicationDoesNotDependOnAdapters() {
        noClasses().that().resideInAPackage("..user.application..")
                .should().dependOnClassesThat().resideInAPackage("..user.adapter..")
                .check(CLASSES);
    }

    @Test
    void adaptersDoNotDependOnEachOther() {
        noClasses().that().resideInAPackage("..adapter.in..")
                .should().dependOnClassesThat().resideInAPackage("..adapter.out..")
                .check(CLASSES);
        noClasses().that().resideInAPackage("..adapter.out.persistence..")
                .should().dependOnClassesThat().resideInAnyPackage("..adapter.in..", "..adapter.out.security..")
                .check(CLASSES);
    }
}
