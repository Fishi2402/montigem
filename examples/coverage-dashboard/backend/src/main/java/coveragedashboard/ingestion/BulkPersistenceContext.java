package coveragedashboard.ingestion;

import coveragedashboard.AggregatedCoverageReport;
import coveragedashboard.AggregatedCoverageReportBuilder;
import coveragedashboard.AggregatedCoverageReportDAO;
import coveragedashboard.CoverageColumnRange;
import coveragedashboard.CoverageColumnRangeBuilder;
import coveragedashboard.CoverageColumnRangeDAO;
import coveragedashboard.CoverageDashboardDAOFactory;
import coveragedashboard.CoverageDashboardManager;
import coveragedashboard.CoverageDashboardManagerImpl;
import coveragedashboard.CoverageMetrics;
import coveragedashboard.CoverageMetricsBuilder;
import coveragedashboard.CoverageMetricsDAO;
import coveragedashboard.CoverageModule;
import coveragedashboard.CoverageModuleBuilder;
import coveragedashboard.CoverageModuleDAO;
import coveragedashboard.CoveragePerspective;
import coveragedashboard.CoveragePerspectiveBuilder;
import coveragedashboard.CoveragePerspectiveDAO;
import coveragedashboard.CoverageReport;
import coveragedashboard.CoverageReportBuilder;
import coveragedashboard.CoverageReportDAO;
import coveragedashboard.CoverageScope;
import coveragedashboard.CoverageScopeBuilder;
import coveragedashboard.CoverageScopeDAO;
import coveragedashboard.CoverageSourceFile;
import coveragedashboard.CoverageSourceFileBuilder;
import coveragedashboard.CoverageSourceFileDAO;
import coveragedashboard.MeasuredLine;
import coveragedashboard.MeasuredLineBuilder;
import coveragedashboard.MeasuredLineDAO;
import coveragedashboard.Run;
import coveragedashboard.RunBuilder;
import coveragedashboard.RunDAO;
import coveragedashboard.TestGroup;
import coveragedashboard.TestGroupBuilder;
import coveragedashboard.TestGroupDAO;
import coveragedashboard.UnmappedLine;
import coveragedashboard.UnmappedLineBuilder;
import coveragedashboard.UnmappedLineDAO;
import de.se_rwth.commons.logging.Log;
import jsweet.lang.Erased;
import umlp.backendrte.common.NotificationScope;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Thread-local bulk persistence context for coverage ingestion.
 *
 * <p>When active on a SQL-backed {@link CoverageDashboardManagerImpl}, entities built through this
 * context bypass per-row {@code CoverageDashboardDbObserver} inserts (via {@code INTERNAL_deser_mode}
 * + {@link NotificationScope#MINIMAL}) while remaining registered in {@link CoverageDashboardManager},
 * and are flushed in chunked JDBC batches via MontiGem's generated {@code insert*(Collection)} and
 * {@code addMany*(Map)} DAO methods when {@link #flush()} is invoked.
 *
 * <p>When no context is active or in mock test mode, every {@code build*} helper transparently
 * delegates to standard {@code builder.build().get()}.
 */
@Erased
public final class BulkPersistenceContext implements AutoCloseable {

  private static final int ENTITY_CHUNK_SIZE = 5000;
  private static final int ASSOC_PAIR_CHUNK_SIZE = 10000;

  private static final ThreadLocal<BulkPersistenceContext> CURRENT = new ThreadLocal<>();

  private final BulkPersistenceContext previous;
  private final boolean dbBulkActive;

  private final List<CoverageColumnRange> columnRanges = new ArrayList<>();
  private final List<MeasuredLine> measuredLines = new ArrayList<>();
  private final List<UnmappedLine> unmappedLines = new ArrayList<>();
  private final List<CoverageMetrics> metrics = new ArrayList<>();
  private final List<CoverageScope> scopes = new ArrayList<>();
  private final List<CoverageSourceFile> sourceFiles = new ArrayList<>();
  private final List<CoverageModule> modules = new ArrayList<>();
  private final List<CoveragePerspective> perspectives = new ArrayList<>();
  private final List<CoverageReport> reports = new ArrayList<>();
  private final List<AggregatedCoverageReport> aggregatedReports = new ArrayList<>();
  private final List<TestGroup> testGroups = new ArrayList<>();
  private final List<Run> runs = new ArrayList<>();

  private BulkPersistenceContext(BulkPersistenceContext previous, boolean dbBulkActive) {
    this.previous = previous;
    this.dbBulkActive = dbBulkActive;
  }

  public static BulkPersistenceContext begin() {
    BulkPersistenceContext prev = CURRENT.get();
    boolean active = isDatabaseMode();
    BulkPersistenceContext ctx = new BulkPersistenceContext(prev, active);
    CURRENT.set(ctx);
    return ctx;
  }

  private static boolean isDatabaseMode() {
    try {
      return CoverageDashboardManager.getSingleton() instanceof CoverageDashboardManagerImpl;
    } catch (RuntimeException ignored) {
      return false;
    }
  }

  private static BulkPersistenceContext activeContext() {
    BulkPersistenceContext ctx = CURRENT.get();
    return (ctx != null && ctx.dbBulkActive) ? ctx : null;
  }

  // --- Typed build helpers ---

  public static CoverageColumnRange buildColumnRange(CoverageColumnRangeBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    CoverageColumnRange obj = builder.build().get();
    CoverageDashboardManager.addWithScopeCoverageColumnRange(obj, NotificationScope.MINIMAL);
    ctx.columnRanges.add(obj);
    return obj;
  }

  public static MeasuredLine buildMeasuredLine(MeasuredLineBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    MeasuredLine obj = builder.build().get();
    CoverageDashboardManager.addWithScopeMeasuredLine(obj, NotificationScope.MINIMAL);
    ctx.measuredLines.add(obj);
    return obj;
  }

  public static UnmappedLine buildUnmappedLine(UnmappedLineBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    UnmappedLine obj = builder.build().get();
    CoverageDashboardManager.addWithScopeUnmappedLine(obj, NotificationScope.MINIMAL);
    ctx.unmappedLines.add(obj);
    return obj;
  }

  public static CoverageMetrics buildCoverageMetrics(CoverageMetricsBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    CoverageMetrics obj = builder.build().get();
    CoverageDashboardManager.addWithScopeCoverageMetrics(obj, NotificationScope.MINIMAL);
    ctx.metrics.add(obj);
    return obj;
  }

  public static CoverageScope buildCoverageScope(CoverageScopeBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    CoverageScope obj = builder.build().get();
    CoverageDashboardManager.addWithScopeCoverageScope(obj, NotificationScope.MINIMAL);
    ctx.scopes.add(obj);
    return obj;
  }

  public static CoverageSourceFile buildCoverageSourceFile(CoverageSourceFileBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    CoverageSourceFile obj = builder.build().get();
    CoverageDashboardManager.addWithScopeCoverageSourceFile(obj, NotificationScope.MINIMAL);
    ctx.sourceFiles.add(obj);
    return obj;
  }

  public static CoverageModule buildCoverageModule(CoverageModuleBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    CoverageModule obj = builder.build().get();
    CoverageDashboardManager.addWithScopeCoverageModule(obj, NotificationScope.MINIMAL);
    ctx.modules.add(obj);
    return obj;
  }

  public static CoveragePerspective buildCoveragePerspective(CoveragePerspectiveBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    CoveragePerspective obj = builder.build().get();
    CoverageDashboardManager.addWithScopeCoveragePerspective(obj, NotificationScope.MINIMAL);
    ctx.perspectives.add(obj);
    return obj;
  }

  public static CoverageReport buildCoverageReport(CoverageReportBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    CoverageReport obj = builder.build().get();
    CoverageDashboardManager.addWithScopeCoverageReport(obj, NotificationScope.MINIMAL);
    ctx.reports.add(obj);
    return obj;
  }

  public static AggregatedCoverageReport buildAggregatedCoverageReport(AggregatedCoverageReportBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    AggregatedCoverageReport obj = builder.build().get();
    CoverageDashboardManager.addWithScopeAggregatedCoverageReport(obj, NotificationScope.MINIMAL);
    ctx.aggregatedReports.add(obj);
    return obj;
  }

  public static TestGroup buildTestGroup(TestGroupBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    TestGroup obj = builder.build().get();
    CoverageDashboardManager.addWithScopeTestGroup(obj, NotificationScope.MINIMAL);
    ctx.testGroups.add(obj);
    return obj;
  }

  public static Run buildRun(RunBuilder builder) {
    BulkPersistenceContext ctx = activeContext();
    if (ctx == null) {
      return builder.build().get();
    }
    builder.setINTERNAL_deser_mode(true);
    Run obj = builder.build().get();
    CoverageDashboardManager.addWithScopeRun(obj, NotificationScope.MINIMAL);
    ctx.runs.add(obj);
    return obj;
  }

  // --- Flush all entities and associations in chunked batches ---

  public void flush() {
    if (!dbBulkActive) {
      return;
    }
    long startMs = System.currentTimeMillis();

    // 1. Entity tables (bulk insert*(Collection) is defined on concrete SQL *DAO classes)
    flushEntities("CoverageMetrics", metrics,
        batch -> ((CoverageMetricsDAO) CoverageDashboardDAOFactory.getCoverageMetricsDAO()).insertCoverageMetrics(batch));
    flushEntities("CoverageColumnRange", columnRanges,
        batch -> ((CoverageColumnRangeDAO) CoverageDashboardDAOFactory.getCoverageColumnRangeDAO()).insertCoverageColumnRange(batch));
    flushEntities("MeasuredLine", measuredLines,
        batch -> ((MeasuredLineDAO) CoverageDashboardDAOFactory.getMeasuredLineDAO()).insertMeasuredLine(batch));
    flushEntities("UnmappedLine", unmappedLines,
        batch -> ((UnmappedLineDAO) CoverageDashboardDAOFactory.getUnmappedLineDAO()).insertUnmappedLine(batch));
    flushEntities("CoverageScope", scopes,
        batch -> ((CoverageScopeDAO) CoverageDashboardDAOFactory.getCoverageScopeDAO()).insertCoverageScope(batch));
    flushEntities("CoverageSourceFile", sourceFiles,
        batch -> ((CoverageSourceFileDAO) CoverageDashboardDAOFactory.getCoverageSourceFileDAO()).insertCoverageSourceFile(batch));
    flushEntities("CoverageModule", modules,
        batch -> ((CoverageModuleDAO) CoverageDashboardDAOFactory.getCoverageModuleDAO()).insertCoverageModule(batch));
    flushEntities("CoveragePerspective", perspectives,
        batch -> ((CoveragePerspectiveDAO) CoverageDashboardDAOFactory.getCoveragePerspectiveDAO()).insertCoveragePerspective(batch));
    flushEntities("CoverageReport", reports,
        batch -> ((CoverageReportDAO) CoverageDashboardDAOFactory.getCoverageReportDAO()).insertCoverageReport(batch));
    flushEntities("AggregatedCoverageReport", aggregatedReports,
        batch -> ((AggregatedCoverageReportDAO) CoverageDashboardDAOFactory.getAggregatedCoverageReportDAO()).insertAggregatedCoverageReport(batch));
    flushEntities("TestGroup", testGroups,
        batch -> ((TestGroupDAO) CoverageDashboardDAOFactory.getTestGroupDAO()).insertTestGroup(batch));
    flushEntities("Run", runs,
        batch -> ((RunDAO) CoverageDashboardDAOFactory.getRunDAO()).insertRun(batch));

    // 2. Association tables
    flushAssoc("MeasuredLine.columnRanges",
        collectMultiAssoc(measuredLines, MeasuredLine::getGemId, o -> o._internal_getColumnRangesGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocMeasuredLine_measuredLine_columnRanges_coverageColumnRangeDAO()
            .addManyMeasuredLine_measuredLine_columnRanges_coverageColumnRange(batch));

    flushAssoc("CoverageScope.metrics",
        collectSingleAssoc(scopes, CoverageScope::getGemId, o -> o.getMetricsGem().getGemId()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageScope_coverageScope_metrics_coverageMetricsDAO()
            .addManyCoverageScope_coverageScope_metrics_coverageMetrics(batch));

    flushAssoc("CoverageScope.subScopes",
        collectMultiAssoc(scopes, CoverageScope::getGemId, o -> o._internal_getSubScopesGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageScope_coverageScope_subScopes_coverageScopeDAO()
            .addManyCoverageScope_coverageScope_subScopes_coverageScope(batch));

    flushAssoc("CoverageSourceFile.metrics",
        collectSingleAssoc(sourceFiles, CoverageSourceFile::getGemId, o -> o.getMetricsGem().getGemId()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageSourceFile_coverageSourceFile_metrics_coverageMetricsDAO()
            .addManyCoverageSourceFile_coverageSourceFile_metrics_coverageMetrics(batch));

    flushAssoc("CoverageSourceFile.lines",
        collectMultiAssoc(sourceFiles, CoverageSourceFile::getGemId, o -> o._internal_getLinesGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageSourceFile_coverageSourceFile_lines_coverageLineDAO()
            .addManyCoverageSourceFile_coverageSourceFile_lines_coverageLine(batch));

    flushAssoc("CoverageSourceFile.scopes",
        collectMultiAssoc(sourceFiles, CoverageSourceFile::getGemId, o -> o._internal_getScopesGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageSourceFile_coverageSourceFile_scopes_coverageScopeDAO()
            .addManyCoverageSourceFile_coverageSourceFile_scopes_coverageScope(batch));

    flushAssoc("CoverageSourceFile.generatedBy",
        collectMultiAssoc(sourceFiles, CoverageSourceFile::getGemId, o -> o._internal_getGeneratedByGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageSourceFile_coverageSourceFile_generatedBy_coverageSourceFileDAO()
            .addManyCoverageSourceFile_coverageSourceFile_generatedBy_coverageSourceFile(batch));

    flushAssoc("CoverageModule.metrics",
        collectSingleAssoc(modules, CoverageModule::getGemId, o -> o.getMetricsGem().getGemId()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageModule_coverageModule_metrics_coverageMetricsDAO()
            .addManyCoverageModule_coverageModule_metrics_coverageMetrics(batch));

    flushAssoc("CoverageModule.sourceFiles",
        collectMultiAssoc(modules, CoverageModule::getGemId, o -> o._internal_getSourceFilesGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageModule_coverageModule_sourceFiles_coverageSourceFileDAO()
            .addManyCoverageModule_coverageModule_sourceFiles_coverageSourceFile(batch));

    flushAssoc("CoverageModule.subModules",
        collectMultiAssoc(modules, CoverageModule::getGemId, o -> o._internal_getSubModulesGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageModule_coverageModule_subModules_coverageModuleDAO()
            .addManyCoverageModule_coverageModule_subModules_coverageModule(batch));

    flushAssoc("CoveragePerspective.rootModule",
        collectSingleAssoc(perspectives, CoveragePerspective::getGemId, o -> o.getRootModuleGem().getGemId()),
        batch -> CoverageDashboardDAOFactory.getAssocCoveragePerspective_coveragePerspective_rootModule_coverageModuleDAO()
            .addManyCoveragePerspective_coveragePerspective_rootModule_coverageModule(batch));

    flushAssoc("CoverageReport.directPerspective",
        collectSingleAssoc(reports, CoverageReport::getGemId, o -> o.getDirectPerspectiveGem().getGemId()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageReport_coverageReport_directPerspective_coveragePerspectiveDAO()
            .addManyCoverageReport_coverageReport_directPerspective_coveragePerspective(batch));

    flushAssoc("CoverageReport.aggregatedPerspectives",
        collectMultiAssoc(reports, CoverageReport::getGemId, o -> o._internal_getAggregatedPerspectivesGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocCoverageReport_coverageReport_aggregatedPerspectives_coveragePerspectiveDAO()
            .addManyCoverageReport_coverageReport_aggregatedPerspectives_coveragePerspective(batch));

    flushAssoc("AggregatedCoverageReport.sourceReports",
        collectMultiAssoc(aggregatedReports, AggregatedCoverageReport::getGemId,
            o -> o._internal_getSourceReportsGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocAggregatedCoverageReport_aggregatedCoverageReport_sourceReports_coverageReportDAO()
            .addManyAggregatedCoverageReport_aggregatedCoverageReport_sourceReports_coverageReport(batch));

    flushAssoc("AggregatedCoverageReport.perspectives",
        collectMultiAssoc(aggregatedReports, AggregatedCoverageReport::getGemId,
            o -> o._internal_getPerspectivesGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocAggregatedCoverageReport_aggregatedCoverageReport_perspectives_coveragePerspectiveDAO()
            .addManyAggregatedCoverageReport_aggregatedCoverageReport_perspectives_coveragePerspective(batch));

    flushAssoc("TestGroup.reports",
        collectMultiAssoc(testGroups, TestGroup::getGemId, o -> o._internal_getReportsGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocTestGroup_testGroup_reports_coverageReportDAO()
            .addManyTestGroup_testGroup_reports_coverageReport(batch));

    flushAssoc("Run.testGroups",
        collectMultiAssoc(runs, Run::getGemId, o -> o._internal_getTestGroupsGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocRun_run_testGroups_testGroupDAO()
            .addManyRun_run_testGroups_testGroup(batch));

    flushAssoc("Run.aggregatedReports",
        collectMultiAssoc(runs, Run::getGemId, o -> o._internal_getAggregatedReportsGemList().getIDs()),
        batch -> CoverageDashboardDAOFactory.getAssocRun_run_aggregatedReports_aggregatedCoverageReportDAO()
            .addManyRun_run_aggregatedReports_aggregatedCoverageReport(batch));

    long elapsedMs = System.currentTimeMillis() - startMs;
    Log.info(
        "Bulk-persisted run in " + elapsedMs + " ms ("
            + sourceFiles.size() + " files, "
            + measuredLines.size() + " measured lines, "
            + unmappedLines.size() + " unmapped lines, "
            + columnRanges.size() + " column ranges, "
            + modules.size() + " modules).",
        BulkPersistenceContext.class.getName());

    clearBuffers();
  }

  private <T> void flushEntities(String label, List<T> items, Function<Collection<T>, Boolean> inserter) {
    if (items.isEmpty()) {
      return;
    }
    for (int i = 0; i < items.size(); i += ENTITY_CHUNK_SIZE) {
      List<T> chunk = items.subList(i, Math.min(i + ENTITY_CHUNK_SIZE, items.size()));
      Boolean ok = inserter.apply(chunk);
      if (!Boolean.TRUE.equals(ok)) {
        throw new IllegalStateException("Bulk DAO insert failed for " + label + " (chunk size " + chunk.size() + ").");
      }
    }
  }

  private void flushAssoc(String label, Map<Long, List<Long>> fullMap, Function<Map<Long, List<Long>>, Boolean> inserter) {
    if (fullMap.isEmpty()) {
      return;
    }
    Map<Long, List<Long>> chunk = new LinkedHashMap<>();
    int pairCount = 0;
    for (Map.Entry<Long, List<Long>> entry : fullMap.entrySet()) {
      List<Long> rhs = entry.getValue();
      if (rhs == null || rhs.isEmpty()) {
        continue;
      }
      if (pairCount > 0 && pairCount + rhs.size() > ASSOC_PAIR_CHUNK_SIZE) {
        if (!Boolean.TRUE.equals(inserter.apply(chunk))) {
          throw new IllegalStateException("Bulk association DAO insert failed for " + label + ".");
        }
        chunk.clear();
        pairCount = 0;
      }
      chunk.put(entry.getKey(), rhs);
      pairCount += rhs.size();
    }
    if (!chunk.isEmpty()) {
      if (!Boolean.TRUE.equals(inserter.apply(chunk))) {
        throw new IllegalStateException("Bulk association DAO insert failed for " + label + ".");
      }
    }
  }

  private <T> Map<Long, List<Long>> collectSingleAssoc(
      List<T> items,
      Function<T, Long> lhsIdExtractor,
      Function<T, Long> rhsIdExtractor) {
    Map<Long, List<Long>> map = new LinkedHashMap<>();
    for (T item : items) {
      Long rhsId = rhsIdExtractor.apply(item);
      if (rhsId != null && rhsId != -1L) {
        map.put(lhsIdExtractor.apply(item), Collections.singletonList(rhsId));
      }
    }
    return map;
  }

  private <T> Map<Long, List<Long>> collectMultiAssoc(
      List<T> items,
      Function<T, Long> lhsIdExtractor,
      Function<T, List<Long>> rhsIdsExtractor) {
    Map<Long, List<Long>> map = new LinkedHashMap<>();
    for (T item : items) {
      List<Long> rhsIds = rhsIdsExtractor.apply(item);
      if (rhsIds != null && !rhsIds.isEmpty()) {
        map.put(lhsIdExtractor.apply(item), rhsIds);
      }
    }
    return map;
  }

  private void clearBuffers() {
    columnRanges.clear();
    measuredLines.clear();
    unmappedLines.clear();
    metrics.clear();
    scopes.clear();
    sourceFiles.clear();
    modules.clear();
    perspectives.clear();
    reports.clear();
    aggregatedReports.clear();
    testGroups.clear();
    runs.clear();
  }

  @Override
  public void close() {
    clearBuffers();
    if (previous == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(previous);
    }
  }
}
