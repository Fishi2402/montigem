package coveragedashboard.ingestion;

import coveragedashboard.CoverageModule;
import coveragedashboard.CoverageReport;
import coveragedashboard.CoverageSourceFile;
import coveragedashboard.ReportType;
import coveragedashboard.test_infrastructure.CoverageDashboardMockTestSetup;
import org.junit.jupiter.api.Test;
import umlp.test_rte.ClientSetup;

import java.io.File;
import java.net.URL;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

public class C8JsonCoverageParserTest extends CoverageDashboardMockTestSetup {

  public C8JsonCoverageParserTest(){
    super(ClientSetup.of(1));
  }


  @Test
  void c8ParsingTest() throws Exception {
    URL resourceUrl = getClass().getResource("/ingestion/mock-c8-coverage.json");
    assertNotNull(resourceUrl, "Mock JSON file not found in resources");
    File mockFile = new File(resourceUrl.toURI());

    C8JsonCoverageParser parser = new C8JsonCoverageParser();
    Path basePath = Paths.get("/some/CI/dependet/path/frontend/build/app/");
    Path rootPath = Paths.get("/some/root/path/");

    CoverageReport report = parser.parse(mockFile, "Test Report", basePath, rootPath, null);

    assertNotNull(report);
    assertEquals("Test Report", report.getName());
    assertEquals(ReportType.GENERATED_CODE_TEST, report.getType());

    CoverageModule rootModule = report.getDirectPerspective().getRootModule();
    assertNotNull(rootModule);

    CoverageModule guiModule = rootModule.getSubModules(0);
    assertEquals("gui2java2ts", guiModule.getName());

    CoverageSourceFile navbarFile = guiModule.getSourceFiles(0);
    assertEquals("Navbar.ts", navbarFile.getName());
    assertEquals(Paths.get("gui2java2ts/Navbar.ts").toString(), navbarFile.getPath());

    assertEquals(1, navbarFile.getMetrics().getCoveredInstructions());
    assertEquals(1, navbarFile.getMetrics().getMissedInstructions());
    assertEquals(1, navbarFile.getMetrics().getCoveredBranches());
    assertEquals(1, navbarFile.getMetrics().getMissedBranches());
  }

  @Test
  void testNormalizeMappingsUniformZeroBasedSourceMapV3() {
    de.monticore.sourcemap.DecodedMapping mapping = new de.monticore.sourcemap.DecodedMapping(
        14, 0, null, 8, 1, null
    );
    de.monticore.sourcemap.DecodedSourceMap sourceMap = new de.monticore.sourcemap.DecodedSourceMap(
        "Navbar.ts", java.util.List.of(), java.util.List.of(mapping)
    );

    // Case 1: JSweet source map (0-based Source Map V3, target .ts)
    String jsweetContent = "{\"version\":3,\"file\":\"Navbar.ts\",\"mappings\":\"A;;;;;;;;;;;;;;AAQC,C;\"}";
    java.util.List<de.monticore.sourcemap.DecodedMapping> jsweetResult =
        C8JsonCoverageParser.normalizeMappings(sourceMap, jsweetContent, "Navbar.ts");
    assertEquals(15, jsweetResult.get(0).generatedLine());
    assertEquals(9, jsweetResult.get(0).originalLine());

    // Case 2: MontiCore standard source map (0-based Source Map V3, target .java)
    de.monticore.sourcemap.DecodedMapping mcMapping = new de.monticore.sourcemap.DecodedMapping(
        8, 0, null, 3, 0, null
    );
    de.monticore.sourcemap.DecodedSourceMap mcSourceMap = new de.monticore.sourcemap.DecodedSourceMap(
        "NavbarTOP.java", java.util.List.of(), java.util.List.of(mcMapping)
    );
    String mcContent = "{\"version\":3,\"file\":\"NavbarTOP.java\",\"mappings\":\"AAGA;AACA;AACA;\"}";
    java.util.List<de.monticore.sourcemap.DecodedMapping> mcResult =
        C8JsonCoverageParser.normalizeMappings(mcSourceMap, mcContent, "NavbarTOP.java");
    // Standard 0-based lines must be shifted by +1 to become 1-based
    assertEquals(9, mcResult.get(0).generatedLine());
    assertEquals(4, mcResult.get(0).originalLine());
  }

  @Test
  void testFullLineMissedBranchIsClassifiedAsMissedNotPartial(@org.junit.jupiter.api.io.TempDir Path tempDir) throws Exception {
    Path tsFile = tempDir.resolve("frontend/build/umlpJava2ts/ADeSer.ts");
    java.nio.file.Files.createDirectories(tsFile.getParent());
    // Line 1: covered if condition
    // Line 2: untaken single-line if-body ("            return res;", cols 12..23) -> must be MISSED
    // Line 3: true intra-line partial ("        const x = a ? b : c;", missed branch cols 26..28) -> must be PARTIAL
    java.nio.file.Files.writeString(tsFile,
        "        if (cond) {\n"
            + "            return res;\n"
            + "        const x = a ? b : c;\n");

    String jsonKey = tempDir.resolve("frontend/build/app/dist/client/browser/umlpJava2ts/ADeSer.ts")
        .toAbsolutePath().normalize().toString().replace('\\', '/');
    String c8Json = "{\n"
        + "  \"" + jsonKey + "\": {\n"
        + "    \"path\": \"" + jsonKey + "\",\n"
        + "    \"statementMap\": {\n"
        + "      \"0\": {\"start\":{\"line\":1,\"column\":0},\"end\":{\"line\":1,\"column\":19}},\n"
        + "      \"1\": {\"start\":{\"line\":2,\"column\":0},\"end\":{\"line\":2,\"column\":23}},\n"
        + "      \"2\": {\"start\":{\"line\":3,\"column\":0},\"end\":{\"line\":3,\"column\":28}}\n"
        + "    },\n"
        + "    \"fnMap\": {},\n"
        + "    \"branchMap\": {\n"
        + "      \"0\": {\"loc\":{\"start\":{\"line\":2,\"column\":12},\"end\":{\"line\":2,\"column\":23}},\"type\":\"branch\",\"locations\":[{\"start\":{\"line\":2,\"column\":12},\"end\":{\"line\":2,\"column\":23}}]},\n"
        + "      \"1\": {\"loc\":{\"start\":{\"line\":3,\"column\":26},\"end\":{\"line\":3,\"column\":28}},\"type\":\"branch\",\"locations\":[{\"start\":{\"line\":3,\"column\":26},\"end\":{\"line\":3,\"column\":28}}]}\n"
        + "    },\n"
        + "    \"s\": {\"0\": 20, \"1\": 20, \"2\": 20},\n"
        + "    \"f\": {},\n"
        + "    \"b\": {\"0\": [0], \"1\": [0]}\n"
        + "  }\n"
        + "}\n";
    Path reportFile = tempDir.resolve("coverage-final.json");
    java.nio.file.Files.writeString(reportFile, c8Json);

    C8JsonCoverageParser parser = new C8JsonCoverageParser();
    CoverageReport report = parser.parse(
        reportFile.toFile(),
        "Test Report",
        tempDir.resolve("frontend/build/app/dist/client/browser"),
        tempDir,
        null);

    CoverageSourceFile parsedFile = report.getDirectPerspective().getRootModule()
        .getSubModules(0).getSourceFiles(0);

    // Line 1: COVERED, Line 2: MISSED (full-line untaken branch body), Line 3: PARTIAL (intra-line ternary)
    assertEquals(1, parsedFile.getMetrics().getCoveredLines());
    assertEquals(1, parsedFile.getMetrics().getMissedLines());
    assertEquals(1, parsedFile.getMetrics().getPartialLines());
    assertEquals(2, parsedFile.getMetrics().getCoveredInstructions());
    assertEquals(1, parsedFile.getMetrics().getMissedInstructions());
  }
}
