package stirling.software.jpdfium;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import java.lang.foreign.Arena;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Architecture invariants from CONTRIBUTING.md: raw bindings and auto/global
 * arenas stay inside panama, and the exception layer stays dependency-free of
 * the native, document, and redaction layers.
 */
@AnalyzeClasses(packages = "stirling.software.jpdfium",
        importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    private static final String JPDFIUM_H_CLASS =
            "stirling.software.jpdfium.panama.JpdfiumH";

    @ArchTest
    static final ArchRule directJpdfiumHAccessIsPanamaOnly = noClasses()
            .that().resideOutsideOfPackage("..panama..")
            .and().doNotHaveFullyQualifiedName(
                    "stirling.software.jpdfium.doc.PdfImageOptimizer")
            .and().doNotHaveFullyQualifiedName(
                    "stirling.software.jpdfium.doc.PdfFormRenderer")
            .and().doNotHaveFullyQualifiedName(
                    "stirling.software.jpdfium.doc.PdfPageImporter")
            .should().accessClassesThat().haveFullyQualifiedName(JPDFIUM_H_CLASS);

    @ArchTest
    static final ArchRule autoArenaIsPanamaOnly = noClasses()
            .that().resideOutsideOfPackage("..panama..")
            .should().callMethod(Arena.class, "ofAuto");

    @ArchTest
    static final ArchRule globalArenaIsPanamaOnly = noClasses()
            .that().resideOutsideOfPackage("..panama..")
            .should().callMethod(Arena.class, "global");

    @ArchTest
    static final ArchRule exceptionsAreALeafPackage = noClasses()
            .that().resideInAPackage("stirling.software.jpdfium.exception..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "..panama..", "..doc..", "..redact..");
}
