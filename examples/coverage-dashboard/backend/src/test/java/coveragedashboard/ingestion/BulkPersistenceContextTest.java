package coveragedashboard.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import coveragedashboard.AggregatedCoverageReport;
import coveragedashboard.ArtifactCategory;
import coveragedashboard.ColumnRangeType;
import coveragedashboard.CoverageColumnRange;
import coveragedashboard.CoverageDashboardManager;
import coveragedashboard.CoverageDashboardManagerImpl;
import coveragedashboard.CoverageLine;
import coveragedashboard.CoverageMetrics;
import coveragedashboard.CoverageModule;
import coveragedashboard.CoveragePerspective;
import coveragedashboard.CoverageReport;
import coveragedashboard.CoverageScope;
import coveragedashboard.CoverageSourceFile;
import coveragedashboard.MeasuredLine;
import coveragedashboard.PerspectiveType;
import coveragedashboard.ReportType;
import coveragedashboard.Run;
import coveragedashboard.TestGroup;
import coveragedashboard.UnmappedLine;
import coveragedashboard.service.ArtifactStorageService;
import coveragedashboard.service.IngestionProperties;
import coveragedashboard.service.RunIngestionService;
import coveragedashboard.service.dto.RunIngestionResponse;
import de.monticore.io.FileReaderWriter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import umlp.backendrte.common.DatabaseAccessManager;
import umlp.backendrte.common.DatabaseAccessManager4SQL;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BulkPersistenceContextTest {

  private static final class InMemoryH2AccessManager extends DatabaseAccessManager4SQL {
    static void initH2() {
      InMemoryH2AccessManager impl = new InMemoryH2AccessManager();
      DatabaseAccessManager.setInstance(impl);
      impl._setup();
    }

    @Override
    protected void _setup() {
      Properties props = new Properties();
      props.setProperty("user", "sa");
      props.setProperty("password", "");
      createDataSource("jdbc:h2:mem:bulk_test_db;DB_CLOSE_DELAY=-1", props);
    }
  }

  @BeforeAll
  static void initInMemoryH2() {
    InMemoryH2AccessManager.initH2();
    CoverageDashboardManagerImpl.init();
    URL schemaUrl = BulkPersistenceContextTest.class.getResource("/CoverageDashboard.sql");
    assertTrue(schemaUrl != null, "CoverageDashboard.sql resource must exist");
    DatabaseAccessManager4SQL.initSchema(FileReaderWriter.readFromFile(schemaUrl));
  }

  @AfterAll
  static void tearDownH2() {
    DatabaseAccessManager.closeConnection();
  }

  @Test
  void bulkFlushesFullRunHierarchyAndReloadsFromSql() {
    long runId;
    try (BulkPersistenceContext bulk = BulkPersistenceContext.begin()) {
      CoverageColumnRange colRange = BulkPersistenceContext.buildColumnRange(
          CoverageDashboardManager.coverageColumnRangeBuilder()
              .fromColumn(0).toColumn(12).hits(3).type(ColumnRangeType.STATEMENT));

      MeasuredLine measuredLine = BulkPersistenceContext.buildMeasuredLine(
          CoverageDashboardManager.measuredLineBuilder()
              .lineNumber(10)
              .coveredInstructions(4).missedInstructions(1)
              .coveredBranches(1).missedBranches(0)
              .columnRangesAdd(colRange));

      UnmappedLine unmappedLine = BulkPersistenceContext.buildUnmappedLine(
          CoverageDashboardManager.unmappedLineBuilder().lineNumber(11));

      CoverageMetrics scopeMetrics = BulkPersistenceContext.buildCoverageMetrics(
          CoverageDashboardManager.coverageMetricsBuilder()
              .coveredInstructions(4).missedInstructions(1)
              .coveredBranches(1).missedBranches(0)
              .coveredLines(1).partialLines(0).missedLines(0).unmappedLines(0));

      CoverageScope scope = BulkPersistenceContext.buildCoverageScope(
          CoverageDashboardManager.coverageScopeBuilder()
              .name("doWork").startLine(10).startColumn(0).endLine(12).endColumn(1)
              .metrics(scopeMetrics));

      CoverageMetrics templateMetrics = BulkPersistenceContext.buildCoverageMetrics(
          CoverageDashboardManager.coverageMetricsBuilder()
              .coveredInstructions(1).missedInstructions(0)
              .coveredBranches(0).missedBranches(0)
              .coveredLines(1).partialLines(0).missedLines(0).unmappedLines(0));

      MeasuredLine tplLine = BulkPersistenceContext.buildMeasuredLine(
          CoverageDashboardManager.measuredLineBuilder()
              .lineNumber(1)
              .coveredInstructions(1).missedInstructions(0)
              .coveredBranches(0).missedBranches(0));

      CoverageSourceFile templateFile = BulkPersistenceContext.buildCoverageSourceFile(
          CoverageDashboardManager.coverageSourceFileBuilder()
              .name("Class.ftl").path("templates/Class.ftl").physicalPath("/tmp/Class.ftl")
              .category(ArtifactCategory.TEMPLATE)
              .metrics(templateMetrics)
              .linesAdd(tplLine));

      CoverageMetrics fileMetrics = BulkPersistenceContext.buildCoverageMetrics(
          CoverageDashboardManager.coverageMetricsBuilder()
              .coveredInstructions(4).missedInstructions(1)
              .coveredBranches(1).missedBranches(0)
              .coveredLines(1).partialLines(0).missedLines(0).unmappedLines(1));

      CoverageSourceFile sourceFile = BulkPersistenceContext.buildCoverageSourceFile(
          CoverageDashboardManager.coverageSourceFileBuilder()
              .name("Demo.java").path("pkg/Demo.java").physicalPath("/tmp/Demo.java")
              .category(ArtifactCategory.GENERATED)
              .metrics(fileMetrics)
              .linesAdd(measuredLine)
              .linesAdd(unmappedLine)
              .scopesAdd(scope)
              .generatedByAdd(templateFile));

      CoverageModuleAggregator aggregator = new CoverageModuleAggregator();
      CoverageModule rootModule = aggregator.groupFilesInModules(List.of(sourceFile));
      CoverageModule ftlModule = aggregator.groupDependentFilesByExtension("ftl", List.of(sourceFile));

      CoveragePerspective direct = BulkPersistenceContext.buildCoveragePerspective(
          CoverageDashboardManager.coveragePerspectiveBuilder()
              .name("JAVA").type(PerspectiveType.MEASURED_ROOT).rootModule(rootModule).coverageValue(0.8));

      CoveragePerspective aggFtl = BulkPersistenceContext.buildCoveragePerspective(
          CoverageDashboardManager.coveragePerspectiveBuilder()
              .name("FTL").type(PerspectiveType.AGGREGATED).rootModule(ftlModule).coverageValue(1.0));

      CoverageReport report = BulkPersistenceContext.buildCoverageReport(
          CoverageDashboardManager.coverageReportBuilder()
              .name("Unit Report").type(ReportType.GENERATED_CODE_TEST)
              .directPerspective(direct)
              .aggregatedPerspectivesAdd(aggFtl)
              .coverageValue(0.88));

      CoverageModule mergedMod = aggregator.mergeFilesInModules(List.of(templateFile));
      CoveragePerspective mergedFtl = BulkPersistenceContext.buildCoveragePerspective(
          CoverageDashboardManager.coveragePerspectiveBuilder()
              .name("FTL").type(PerspectiveType.AGGREGATED).rootModule(mergedMod).coverageValue(1.0));

      AggregatedCoverageReport mergedReport = BulkPersistenceContext.buildAggregatedCoverageReport(
          CoverageDashboardManager.aggregatedCoverageReportBuilder()
              .name("Merged FTL").coverageValue(1.0)
              .sourceReportsAdd(report)
              .perspectivesAdd(mergedFtl));

      TestGroup group = BulkPersistenceContext.buildTestGroup(
          CoverageDashboardManager.testGroupBuilder()
              .name("demo-group").cci(0.88).reportsAdd(report));

      Run run = BulkPersistenceContext.buildRun(
          CoverageDashboardManager.runBuilder()
              .commitHash("abc12345").branchName("dev")
              .timestamp(LocalDateTime.of(2026, 11, 29, 21, 0))
              .cci(1.0)
              .testGroupsAdd(group)
              .aggregatedReportsAdd(mergedReport));

      runId = run.getGemId();
      bulk.flush();
    }

    // Re-initialize manager with empty in-memory cache so everything MUST be reloaded from H2 SQL!
    CoverageDashboardManagerImpl.init();

    Optional<Run> reloadedOpt = CoverageDashboardManager.runOpt(runId);
    assertTrue(reloadedOpt.isPresent(), "Run must reload from SQL after bulk flush");
    Run reloadedRun = reloadedOpt.get();
    assertEquals("abc12345", reloadedRun.getCommitHash());
    assertEquals(1.0, reloadedRun.getCci(), 1e-6);
    assertEquals(1, reloadedRun.getTestGroupsList().size());
    assertEquals(1, reloadedRun.getAggregatedReportsList().size());

    TestGroup reloadedGroup = reloadedRun.getTestGroups(0);
    assertEquals("demo-group", reloadedGroup.getName());
    assertEquals(1, reloadedGroup.getReportsList().size());

    CoverageReport reloadedReport = reloadedGroup.getReports(0);
    assertEquals("Unit Report", reloadedReport.getName());
    assertEquals(1, reloadedReport.getAggregatedPerspectivesList().size());

    CoverageModule reloadedRoot = reloadedReport.getDirectPerspective().getRootModule();
    assertEquals(4, reloadedRoot.getMetrics().getCoveredInstructions());
    assertEquals(1, reloadedRoot.getSubModulesList().size());

    CoverageSourceFile reloadedFile = reloadedRoot.getSubModules(0).getSourceFiles(0);
    assertEquals("Demo.java", reloadedFile.getName());
    assertEquals(2, reloadedFile.getLinesList().size());
    assertEquals(1, reloadedFile.getScopesList().size());
    assertEquals("doWork", reloadedFile.getScopes(0).getName());
    assertEquals(1, reloadedFile.getGeneratedByList().size());
    assertEquals("Class.ftl", reloadedFile.getGeneratedBy(0).getName());

    boolean foundMeasuredWithColRange = false;
    boolean foundUnmapped = false;
    for (CoverageLine line : reloadedFile.getLinesList()) {
      if (line instanceof MeasuredLine ml && ml.getLineNumber() == 10) {
        assertEquals(1, ml.getColumnRangesList().size());
        assertEquals(12, ml.getColumnRanges(0).getToColumn());
        foundMeasuredWithColRange = true;
      } else if (line instanceof UnmappedLine ul && ul.getLineNumber() == 11) {
        foundUnmapped = true;
      }
    }
    assertTrue(foundMeasuredWithColRange, "MeasuredLine + CoverageColumnRange must reload");
    assertTrue(foundUnmapped, "UnmappedLine must reload");

    AggregatedCoverageReport reloadedMerged = reloadedRun.getAggregatedReports(0);
    assertEquals("Merged FTL", reloadedMerged.getName());
    assertEquals(1, reloadedMerged.getSourceReportsList().size());
    assertEquals(1, reloadedMerged.getPerspectivesList().size());
  }

  @Test
  void runIngestionServiceBuildsResponseFromInMemoryObjectsOnSql(@TempDir Path tempDir) throws Exception {
    String manifestJson = """
        {
          "commitHash": "deadbeef01",
          "branchName": "main",
          "timestamp": "2026-11-29T21:55:00",
          "testGroups": [
            {
              "name": "sql-group",
              "reports": [
                {
                  "name": "JaCoCo SQL Report",
                  "type": "GENERATOR_UNIT_TEST",
                  "reportPath": "reports/jacoco.xml",
                  "basePath": "sources"
                }
              ]
            }
          ]
        }
        """;
    String jacocoXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <report name="demo">
          <package name="pkg">
            <sourcefile name="Sample.java">
              <line nr="1" mi="0" ci="5" mb="0" cb="2"/>
              <counter type="INSTRUCTION" missed="0" covered="5"/>
              <counter type="BRANCH" missed="0" covered="2"/>
              <counter type="LINE" missed="0" covered="1"/>
            </sourcefile>
          </package>
        </report>
        """;
    String sampleSource = "package pkg;\npublic class Sample {}\n";

    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    try (ZipOutputStream zos = new ZipOutputStream(baos)) {
      zos.putNextEntry(new ZipEntry("manifest.json"));
      zos.write(manifestJson.getBytes(StandardCharsets.UTF_8));
      zos.closeEntry();

      zos.putNextEntry(new ZipEntry("reports/jacoco.xml"));
      zos.write(jacocoXml.getBytes(StandardCharsets.UTF_8));
      zos.closeEntry();

      zos.putNextEntry(new ZipEntry("sources/pkg/Sample.java"));
      zos.write(sampleSource.getBytes(StandardCharsets.UTF_8));
      zos.closeEntry();
    }

    IngestionProperties props = new IngestionProperties();
    props.setStorageDir(tempDir);
    ArtifactStorageService storageService = new ArtifactStorageService(props);
    ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    RunIngestionService service = new RunIngestionService(storageService, objectMapper);

    MockMultipartFile archive = new MockMultipartFile(
        "artifact", "bundle.zip", "application/zip", baos.toByteArray());

    RunIngestionResponse response = service.ingestArchive(archive);
    assertEquals("deadbeef01", response.commitHash());
    assertEquals("main", response.branchName());
    assertEquals(1, response.testGroups().size());
    assertEquals("sql-group", response.testGroups().get(0).name());
    assertEquals(1, response.testGroups().get(0).reports().size());
    assertEquals("JaCoCo SQL Report", response.testGroups().get(0).reports().get(0).name());
    assertEquals(ReportType.GENERATOR_UNIT_TEST, response.testGroups().get(0).reports().get(0).type());
    assertEquals(1.0, response.testGroups().get(0).reports().get(0).coverageValue(), 1e-6);
    assertEquals(0, response.mergedReports().size());

    // Confirm the ingested Run is persisted in H2 SQL
    CoverageDashboardManagerImpl.init();
    Optional<Run> reloaded = CoverageDashboardManager.runOpt(response.runId());
    assertTrue(reloaded.isPresent(), "Ingested Run must exist in SQL");
    assertEquals("deadbeef01", reloaded.get().getCommitHash());
  }
}
