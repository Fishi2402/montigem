package coveragedashboard.ingestion;

import coveragedashboard.ArtifactCategory;
import coveragedashboard.CoverageDashboardManager;
import coveragedashboard.CoverageSourceFile;
import coveragedashboard.MeasuredLine;
import coveragedashboard.test_infrastructure.CoverageDashboardMockTestSetup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import umlp.test_rte.ClientSetup;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

public class SourceMapCoverageMapperTest extends CoverageDashboardMockTestSetup {

  public SourceMapCoverageMapperTest() {
    super(ClientSetup.of(1));
  }

  @Test
  void testIntraFileOrMergeAcrossGeneratedLinesAndIntraLinePartial(@TempDir Path tempDir) throws Exception {
    // Source template with 3 lines:
    //   Line 1 (0-based 0): expanded into genLine 1 (COVERED) and genLine 2 (MISSED) -> OR-merge => COVERED
    //   Line 2 (0-based 1): expanded into genLine 3 (PARTIAL: branch/ternary)       -> stays PARTIAL
    //   Line 3 (0-based 2): expanded into genLine 4 (MISSED)                        -> stays MISSED
    Path ftlFile = tempDir.resolve("DoDelete.ftl");
    Files.writeString(ftlFile, "line1\nline2\nline3\n", StandardCharsets.UTF_8);

    Path javaFile = tempDir.resolve("ManagerMock.java");
    Files.writeString(javaFile, "gen1;\ngen2;\ngen3;\ngen4;\n", StandardCharsets.UTF_8);

    // VLQ mappings (1-based genLine -> 0-based origLine):
    //   genLine 1: AAAA -> (genCol=0, src=0, origLine=0, origCol=0)
    //   genLine 2: AAAA -> (genCol=0, src=0, origLine=0, origCol=0)  (delta origLine = 0)
    //   genLine 3: AACA -> (genCol=0, src=0, origLine=1, origCol=0)  (delta origLine = +1)
    //   genLine 4: AACA -> (genCol=0, src=0, origLine=2, origCol=0)  (delta origLine = +1)
    String sourceMapJson = "{\n"
        + "  \"version\": 3,\n"
        + "  \"file\": \"ManagerMock.java\",\n"
        + "  \"sources\": [\"DoDelete.ftl\"],\n"
        + "  \"sourcesContent\": [\"line1\\nline2\\nline3\\n\"],\n"
        + "  \"names\": [],\n"
        + "  \"mappings\": \"AAAA;AAAA;AACA;AACA\"\n"
        + "}\n";
    Path mapFile = tempDir.resolve("ManagerMock.java.map");
    Files.writeString(mapFile, sourceMapJson, StandardCharsets.UTF_8);

    MeasuredLine genLine1Covered = CoverageDashboardManager.measuredLineBuilder()
        .lineNumber(1).coveredInstructions(4).missedInstructions(0).coveredBranches(0).missedBranches(0).build().get();
    MeasuredLine genLine2Missed = CoverageDashboardManager.measuredLineBuilder()
        .lineNumber(2).coveredInstructions(0).missedInstructions(4).coveredBranches(0).missedBranches(0).build().get();
    MeasuredLine genLine3Partial = CoverageDashboardManager.measuredLineBuilder()
        .lineNumber(3).coveredInstructions(3).missedInstructions(0).coveredBranches(1).missedBranches(1).build().get();
    MeasuredLine genLine4Missed = CoverageDashboardManager.measuredLineBuilder()
        .lineNumber(4).coveredInstructions(0).missedInstructions(2).coveredBranches(0).missedBranches(0).build().get();

    CoverageSourceFile targetFile = CoverageDashboardManager.coverageSourceFileBuilder()
        .category(ArtifactCategory.GENERATED)
        .path("ManagerMock.java")
        .name("ManagerMock.java")
        .physicalPath(javaFile.toAbsolutePath().toString())
        .metrics(CoverageDashboardManager.coverageMetricsBuilder()
            .coveredInstructions(7).missedInstructions(6).coveredBranches(1).missedBranches(1)
            .coveredLines(1).partialLines(1).missedLines(2).unmappedLines(0).build().get())
        .linesAdd(genLine1Covered)
        .linesAdd(genLine2Missed)
        .linesAdd(genLine3Partial)
        .linesAdd(genLine4Missed)
        .build().get();

    List<CoverageSourceFile> mappedSources;
    try (SourceMapCoverageMapper mapper = new SourceMapCoverageMapper()) {
      mappedSources = mapper.resolveGenerationSources(
          targetFile.getLinesList(),
          targetFile.getPhysicalPath(),
          targetFile.getName(),
          targetFile.getPath(),
          tempDir
      );
    }

    assertEquals(1, mappedSources.size());
    CoverageSourceFile mappedFtl = mappedSources.get(0);
    assertEquals(1, mappedFtl.getMetrics().getCoveredLines());
    assertEquals(1, mappedFtl.getMetrics().getPartialLines());
    assertEquals(1, mappedFtl.getMetrics().getMissedLines());

    Map<Integer, MeasuredLine> byLine = mappedFtl.getLinesList().stream()
        .filter(MeasuredLine.class::isInstance)
        .map(MeasuredLine.class::cast)
        .collect(Collectors.toMap(MeasuredLine::getLineNumber, l -> l));

    // Line 1: genLine 1 (COVERED) OR genLine 2 (MISSED) -> COVERED (1, 0)
    MeasuredLine line1 = byLine.get(1);
    assertNotNull(line1);
    assertEquals(1, line1.getCoveredInstructions());
    assertEquals(0, line1.getMissedInstructions());

    // Line 2: genLine 3 (PARTIAL branch) -> PARTIAL (1, 1)
    MeasuredLine line2 = byLine.get(2);
    assertNotNull(line2);
    assertEquals(1, line2.getCoveredInstructions());
    assertEquals(1, line2.getMissedInstructions());

    // Line 3: genLine 4 (MISSED) -> MISSED (0, 1)
    MeasuredLine line3 = byLine.get(3);
    assertNotNull(line3);
    assertEquals(0, line3.getCoveredInstructions());
    assertEquals(1, line3.getMissedInstructions());
  }
}
