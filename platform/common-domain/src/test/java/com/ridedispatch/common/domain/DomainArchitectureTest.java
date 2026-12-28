package com.ridedispatch.common.domain;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class DomainArchitectureTest {

    private final JavaClasses classes = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.ridedispatch.common.domain");

    @Test
    void domainDependsOnlyOnTheJdkAndJSpecify() {
        classes().that().resideInAPackage("com.ridedispatch.common.domain..")
                .should().onlyDependOnClassesThat().resideInAnyPackage(
                        "com.ridedispatch.common.domain..", "java..", "org.jspecify.annotations..")
                .check(classes);
    }
}
