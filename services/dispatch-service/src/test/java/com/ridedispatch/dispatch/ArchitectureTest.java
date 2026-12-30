package com.ridedispatch.dispatch;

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
            .importPackages("com.ridedispatch.dispatch");

    @Test
    void applicationDoesNotDependOnAdapters() {
        noClasses().that().resideInAPackage("..dispatch.application..")
                .should().dependOnClassesThat().resideInAPackage("..dispatch.adapter..")
                .check(CLASSES);
    }

    @Test
    void domainIsPlainJava() {
        classes().that().resideInAPackage("..dispatch.domain..")
                .should().onlyDependOnClassesThat().resideInAnyPackage("..dispatch.domain..", "com.ridedispatch.common.domain..",
                        "java..", "org.jspecify..")
                .check(CLASSES);
    }

    @Test
    void adaptersDoNotDependOnEachOther() {
        noClasses().that().resideInAPackage("..adapter.in..")
                .should().dependOnClassesThat().resideInAPackage("..adapter.out..")
                .check(CLASSES);
        noClasses().that().resideInAPackage("..adapter.out..")
                .should().dependOnClassesThat().resideInAPackage("..adapter.in..")
                .check(CLASSES);
    }
}
