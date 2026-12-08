package coveragedashboard.ingestion;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;

import coveragedashboard.ArtifactCategory;
import coveragedashboard.ColumnRangeType;
import coveragedashboard.CoverageColumnRangeBuilder;
import coveragedashboard.CoverageDashboardManager;
import coveragedashboard.MeasuredLine;
import coveragedashboard.MeasuredLineBuilder;
import coveragedashboard.CoverageMetrics;
import coveragedashboard.CoverageModule;
import coveragedashboard.CoveragePerspective;
import coveragedashboard.CoverageReport;
import coveragedashboard.CoverageReportBuilder;
import coveragedashboard.CoverageScope;
import coveragedashboard.CoverageSourceFile;
import coveragedashboard.CoverageSourceFileBuilder;
import coveragedashboard.PerspectiveType;
import coveragedashboard.ReportType;
import coveragedashboard.util.CciCalculator;
import de.monticore.sourcemap.DecodedMapping;
import de.monticore.sourcemap.DecodedSourceMap;
import de.se_rwth.commons.logging.Log;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

class C8JsonCoverageParser implements CoverageReportParser {

  private static final String BUNDLE_PATH = "/dist/client/browser/";
  private static final String BUNDLED_UMLP_2_JAVA_PATH = "/frontend/build/app/umlpJava2ts/";
  private static final String UMLP_2_JAVA_PATH = "/frontend/build/umlpJava2ts/";
  private static final String BUNDLED_GUI_2_JAVA_2_TS_PATH = "/frontend/build/app/gui2java2ts/";
  private static final String GUI_2_JAVA_2_TS_PATH = "/frontend/build/gui2java2ts/";
  private static final String COMPONENT_OBSERVER_MANAGER_PATH = "/frontend/build/umlp2jsweetObserver/";

  private static final Pattern COMPONENT_OBSERVER_MANAGER_PATTERN =
      Pattern.compile("^.*/frontend/build/app/gui2java2ts/[^/]+ComponentObserverManager\\.ts");

  private final JsonFactory jsonFactory;
  private final CoverageModuleAggregator moduleAggregator;
  private final ReportType type;

  C8JsonCoverageParser() {
    this(ReportType.GENERATED_CODE_TEST);
  }

  C8JsonCoverageParser(ReportType type) {
    this(new JsonFactory(), new CoverageModuleAggregator(), type);
  }

  C8JsonCoverageParser(JsonFactory jsonFactory, CoverageModuleAggregator moduleAggregator, ReportType type) {
    this.jsonFactory = Objects.requireNonNull(jsonFactory, "jsonFactory must not be null");
    this.moduleAggregator = Objects.requireNonNull(moduleAggregator, "moduleAggregator must not be null");
    this.type = Objects.requireNonNull(type, "type must not be null");
  }

  @Override
  public CoverageReport parse(
      File jsonFile,
      String reportName,
      Path basePath,
      Path rootPath,
      Map<String, Double> perspectiveWeights) throws IOException {
    Objects.requireNonNull(jsonFile, "jsonFile must not be null");
    Objects.requireNonNull(reportName, "reportName must not be null");

    try (SourceMapCoverageMapper mapper = new SourceMapCoverageMapper();
         JsonParser parser = jsonFactory.createParser(jsonFile)) {

      if (parser.nextToken() != JsonToken.START_OBJECT) {
        throw new IOException("Expected JSON Object root");
      }

      List<CoverageSourceFile> parsedFiles = new ArrayList<>();

      while (parser.nextToken() != JsonToken.END_OBJECT) {
        String outerKeyFilePath = parser.currentName();
        parser.nextToken();

        String internalPath = null;
        Map<String, Range> statementMap = new HashMap<>();
        Map<String, BranchData> branchMap = new HashMap<>();
        Map<String, Integer> statementHits = new HashMap<>();
        Map<String, List<Integer>> branchHits = new HashMap<>();
        Map<String, FnData> fnMap = new HashMap<>();
        Map<String, Integer> fnHits = new HashMap<>();

        while (parser.nextToken() != JsonToken.END_OBJECT) {
          String fieldName = parser.currentName();
          JsonToken token = parser.nextToken();

          if ("path".equals(fieldName) && token == JsonToken.VALUE_STRING) {
            internalPath = parser.getText();
          } else if ("statementMap".equals(fieldName) && token == JsonToken.START_OBJECT) {
            parseStatementMap(parser, statementMap);
          } else if ("branchMap".equals(fieldName) && token == JsonToken.START_OBJECT) {
            parseBranchMap(parser, branchMap);
          } else if ("s".equals(fieldName) && token == JsonToken.START_OBJECT) {
            parseStatementHits(parser, statementHits);
          } else if ("b".equals(fieldName) && token == JsonToken.START_OBJECT) {
            parseBranchHits(parser, branchHits);
          } else if ("fnMap".equals(fieldName) && token == JsonToken.START_OBJECT) {
            parseFnMap(parser, fnMap);
          } else if ("f".equals(fieldName) && token == JsonToken.START_OBJECT) {
            parseFnHits(parser, fnHits);
          } else {
            parser.skipChildren();
          }
        }

        String effectiveFilePath = (internalPath != null && !internalPath.isBlank()) ? internalPath : outerKeyFilePath;

        if (effectiveFilePath != null && isValidSourceFile(effectiveFilePath, rootPath)) {
          parsedFiles.add(createSourceFile(
              mapper, effectiveFilePath, basePath, rootPath,
              statementMap, branchMap, statementHits, branchHits, fnMap, fnHits
          ));
        }
      }

      // The report contains only information for files that have a non-zero coverage, as otherwise
      // the file is not even touched when the app is running and may even be excluded during the
      // bundling process.
      // But as those files are also important and MUST be shown, as they have 0 coverage, check
      // the source-directories for files that are not parsed so far and add them with 0 coverage.
      parsedFiles.addAll(findUncoveredFiles(mapper, basePath, rootPath, parsedFiles));


      CoverageModule rootModule = moduleAggregator.groupFilesInModules(parsedFiles);

      CoveragePerspective directPerspective = BulkPersistenceContext.buildCoveragePerspective(
          CoverageDashboardManager.coveragePerspectiveBuilder()
              .name("TS")
              .rootModule(rootModule)
              .type(PerspectiveType.MEASURED_ROOT)
              .coverageValue(CciCalculator.computeDirectPerspectiveCoverage(rootModule.getMetrics())));

      List<CoveragePerspective> aggregatedPerspectives = new ArrayList<>();

      // Aggregate java files
      CoverageModule javaModule = moduleAggregator.groupDependentFilesByExtension("java", parsedFiles);
      if (!javaModule.getSubModulesList().isEmpty() || !javaModule.getSourceFilesList().isEmpty()) {
        CoveragePerspective javaPerspective = BulkPersistenceContext.buildCoveragePerspective(
            CoverageDashboardManager.coveragePerspectiveBuilder()
                .name("JAVA")
                .rootModule(javaModule)
                .type(PerspectiveType.AGGREGATED)
                .coverageValue(CciCalculator.computeAggregatedPerspectiveCoverage(javaModule.getMetrics())));
        aggregatedPerspectives.add(javaPerspective);
      }

      // Aggregate FTL files
      CoverageModule ftlModule = moduleAggregator.groupDependentFilesByExtension("ftl", parsedFiles);
      if (!ftlModule.getSubModulesList().isEmpty() || !ftlModule.getSourceFilesList().isEmpty()) {
        CoveragePerspective ftlPerspective = BulkPersistenceContext.buildCoveragePerspective(
            CoverageDashboardManager.coveragePerspectiveBuilder()
                .name("FTL")
                .rootModule(ftlModule)
                .type(PerspectiveType.AGGREGATED)
                .coverageValue(CciCalculator.computeAggregatedPerspectiveCoverage(ftlModule.getMetrics())));
        aggregatedPerspectives.add(ftlPerspective);
      }

      double reportCoverage = CciCalculator.computeReportCoverage(
          directPerspective, aggregatedPerspectives, perspectiveWeights);

      CoverageReportBuilder reportBuilder = CoverageDashboardManager.coverageReportBuilder()
          .name(reportName)
          .type(this.type)
          .directPerspective(directPerspective)
          .coverageValue(reportCoverage);

      for (CoveragePerspective aggregated : aggregatedPerspectives) {
        reportBuilder.aggregatedPerspectivesAdd(aggregated);
      }

      return BulkPersistenceContext.buildCoverageReport(reportBuilder);
    }
  }

  private CoverageSourceFile createSourceFile(
      SourceMapCoverageMapper mapper,
      String filePath,
      Path basePath,
      Path rootPath,
      Map<String, Range> statementMap,
      Map<String, BranchData> branchMap,
      Map<String, Integer> statementHits,
      Map<String, List<Integer>> branchHits,
      Map<String, FnData> fnMap,
      Map<String, Integer> fnHits) throws IOException {

    String physicalPath = extractPhysicalPath(filePath, rootPath);
    FileCoverageContext context = new FileCoverageContext();
    extractFunctionScopes(fnMap, fnHits, context);
    Set<Integer> fullLineMissedBranches = findFullLineMissedBranchLines(physicalPath, branchMap, branchHits);
    processStatements(statementMap, statementHits, fullLineMissedBranches, context);
    processBranches(branchMap, branchHits, context);
    finalizeLinesAndDeduplicate(context);

    CoverageSourceFileBuilder fileBuilder = CoverageDashboardManager.coverageSourceFileBuilder()
        .path(extractRelativePath(filePath, basePath))
        .name(extractFileName(filePath))
        .physicalPath(physicalPath)
        .category(ArtifactCategory.GENERATED)
        .scopes(context.scopes)
        .metrics(context.metrics.build());

    context.lines.values().forEach(line -> fileBuilder.linesAdd(BulkPersistenceContext.buildMeasuredLine(line)));

    try {
      fileBuilder.addAllGeneratedBys(mapper.resolveGenerationSources(fileBuilder, rootPath.toAbsolutePath().normalize()));
    } catch (URISyntaxException e) {
      Log.error("Unable to resolve source-map for " + fileBuilder.getPath() + ": " + e.getMessage());
    }

    return BulkPersistenceContext.buildCoverageSourceFile(fileBuilder);
  }

  static List<DecodedMapping> normalizeMappings(
      DecodedSourceMap sourceMap,
      String sourceMapContent,
      String targetFileName) {
    return SourceMapCoverageMapper.normalizeMappings(sourceMap, sourceMapContent, targetFileName);
  }

  private String extractFileName(String fullPath) {
    if (fullPath == null || fullPath.isBlank()) {
      return "unknown";
    }
    return extractFileName(Path.of(fullPath));
  }

  private String extractFileName(Path fullPath) {
    Path fileName = fullPath.normalize().getFileName();
    return fileName != null ? fileName.toString() : "unknown";
  }

  private String extractRelativePath(String filePath, Path basePath) {
    if (filePath == null || filePath.isBlank()) {
      return "unknown";
    }
    return extractRelativePath(Path.of(filePath), basePath);
  }

  private String extractRelativePath(Path filePath, Path basePath) {
    if (basePath == null || !filePath.startsWith(basePath)) {
      return filePath.toString();
    }
    return basePath.relativize(filePath).toString();
  }

  private String extractPhysicalPath(String filePath, Path rootPath) {
    String normalizedFullPath = normalizePhysicalPath(filePath, rootPath);
    String physicalPath = normalizedFullPath.replace(BUNDLE_PATH, "/");

    if (COMPONENT_OBSERVER_MANAGER_PATTERN.matcher(physicalPath).matches()) {
      return physicalPath.replace(BUNDLED_GUI_2_JAVA_2_TS_PATH, COMPONENT_OBSERVER_MANAGER_PATH);
    }

    return physicalPath
        .replace(BUNDLED_GUI_2_JAVA_2_TS_PATH, GUI_2_JAVA_2_TS_PATH)
        .replace(BUNDLED_UMLP_2_JAVA_PATH, UMLP_2_JAVA_PATH);
  }

  private boolean isValidSourceFile(String filePath, Path rootPath) {
    String path = normalizePhysicalPath(filePath, rootPath);
    // Check if this path is from either that gui2java2ts or umlpJava2ts and not some other component
    return path.contains(BUNDLED_GUI_2_JAVA_2_TS_PATH) || path.contains(BUNDLED_UMLP_2_JAVA_PATH);
  }

  private String normalizePhysicalPath(String path, Path rootPath) {
    String normalizedFullPath = rootPath.resolve(Path.of(path))
        .toAbsolutePath()
        .normalize()
        .toString()
        .replace(File.separatorChar, '/');

    return normalizedFullPath.replace(BUNDLE_PATH, "/");
  }

  private void parseStatementMap(JsonParser parser, Map<String, Range> map) throws IOException {
    while (parser.nextToken() != JsonToken.END_OBJECT) {
      String statement = parser.currentName();
      parser.nextToken();
      Range range = parseRange(parser);
      if (range.isValid()) {
        map.put(statement, range);
      }
    }
  }

  private void parseBranchMap(JsonParser parser, Map<String, BranchData> map) throws IOException {
    while (parser.nextToken() != JsonToken.END_OBJECT) {
      String branch = parser.currentName();
      parser.nextToken();

      Range loc = null;
      List<Range> locations = new ArrayList<>();

      while (parser.nextToken() != JsonToken.END_OBJECT) {
        String name = parser.currentName();
        JsonToken token = parser.nextToken();
        if ("loc".equals(name)) {
          loc = parseRange(parser);
        } else if ("locations".equals(name) && token == JsonToken.START_ARRAY) {
          while (parser.nextToken() != JsonToken.END_ARRAY) {
            locations.add(parseRange(parser));
          }
        } else {
          parser.skipChildren();
        }
      }
      map.put(branch, new BranchData(loc, locations));
    }
  }

  private void parseStatementHits(JsonParser parser, Map<String, Integer> map) throws IOException {
    while (parser.nextToken() != JsonToken.END_OBJECT) {
      String id = parser.currentName();
      parser.nextToken();
      map.put(id, parser.getIntValue());
    }
  }

  private void parseBranchHits(JsonParser parser, Map<String, List<Integer>> map) throws IOException {
    while (parser.nextToken() != JsonToken.END_OBJECT) {
      String id = parser.currentName();
      parser.nextToken();

      List<Integer> hits = new ArrayList<>();
      while (parser.nextToken() != JsonToken.END_ARRAY) {
        hits.add(parser.getIntValue());
      }
      map.put(id, hits);
    }
  }

  private Range parseRange(JsonParser parser) throws IOException {
    int startLine = 0;
    int startColumn = 0;
    int endLine = 0;
    int endColumn = 0;

    while (parser.nextToken() != JsonToken.END_OBJECT) {
      String name = parser.currentName();
      JsonToken token = parser.nextToken();

      if ("start".equals(name) && token == JsonToken.START_OBJECT) {
        while (parser.nextToken() != JsonToken.END_OBJECT) {
          String subName = parser.currentName();
          parser.nextToken();
          if ("line".equals(subName)) startLine = parser.getIntValue();
          else if ("column".equals(subName)) startColumn = parser.getIntValue();
          else parser.skipChildren();
        }
      } else if ("end".equals(name) && token == JsonToken.START_OBJECT) {
        while (parser.nextToken() != JsonToken.END_OBJECT) {
          String subName = parser.currentName();
          parser.nextToken();
          if ("line".equals(subName)) endLine = parser.getIntValue();
          else if ("column".equals(subName)) endColumn = parser.getIntValue();
          else parser.skipChildren();
        }
      } else {
        parser.skipChildren();
      }
    }
    return new Range(startLine, startColumn, endLine, endColumn);
  }

  private void parseFnMap(JsonParser parser, Map<String, FnData> map) throws IOException {
    while (parser.nextToken() != JsonToken.END_OBJECT) {
      String id = parser.currentName();
      parser.nextToken();

      String name = null;
      Range decl = null;
      Range loc = null;

      while (parser.nextToken() != JsonToken.END_OBJECT) {
        String fieldName = parser.currentName();
        JsonToken token = parser.nextToken();
        if ("name".equals(fieldName)) {
          name = parser.getText();
        } else if ("decl".equals(fieldName) && token == JsonToken.START_OBJECT) {
          decl = parseRange(parser);
        } else if ("loc".equals(fieldName) && token == JsonToken.START_OBJECT) {
          loc = parseRange(parser);
        } else {
          parser.skipChildren();
        }
      }
      map.put(id, new FnData(name, decl, loc));
    }
  }

  private void parseFnHits(JsonParser parser, Map<String, Integer> map) throws IOException {
    while (parser.nextToken() != JsonToken.END_OBJECT) {
      String id = parser.currentName();
      parser.nextToken();
      map.put(id, parser.getIntValue());
    }
  }

  private void deduplicateRanges(MeasuredLineBuilder lineBuilder, List<CoverageColumnRangeBuilder> rawRanges) {
    if (rawRanges.isEmpty()) {
      return;
    }

    List<CoverageColumnRangeBuilder> baseRanges = new ArrayList<>();
    List<CoverageColumnRangeBuilder> overlayRanges = new ArrayList<>();

    List<CoverageColumnRangeBuilder> missedBranches = rawRanges.stream()
        .filter(r -> r.getType() == ColumnRangeType.BRANCH && r.getHits() == 0)
        .collect(Collectors.toList());

    for (CoverageColumnRangeBuilder r : rawRanges) {
      if (r.getType() == ColumnRangeType.BRANCH) {
        overlayRanges.add(r);
      } else if (r.getType() == ColumnRangeType.STATEMENT) {
        if (r.getHits() > 0) {
          boolean overlapsMissedBranch = missedBranches.stream().anyMatch(mb ->
              mb.getFromColumn() < r.getToColumn() && mb.getToColumn() > r.getFromColumn());
          if (overlapsMissedBranch) {
            r.type(ColumnRangeType.PARTIAL);
          }
        }
        baseRanges.add(r);
      } else {
        baseRanges.add(r);
      }
    }

    flattenLayer(lineBuilder, baseRanges, true);
    flattenLayer(lineBuilder, overlayRanges, false);
  }

  private void flattenLayer(MeasuredLineBuilder lineBuilder, List<CoverageColumnRangeBuilder> ranges, boolean isBaseLayer) {
    if (ranges.isEmpty()) {
      return;
    }

    List<Integer> endpoints = ranges.stream()
        .flatMap(r -> Stream.of(r.getFromColumn(), r.getToColumn()))
        .distinct()
        .sorted()
        .collect(Collectors.toList());

    CoverageColumnRangeBuilder currentSegment = null;
    SegmentState currentState = null;

    for (int i = 0; i < endpoints.size() - 1; i++) {
      int startCol = endpoints.get(i);
      int endCol = endpoints.get(i + 1);

      SegmentState state = isBaseLayer
          ? evaluateBaseSegment(startCol, endCol, ranges)
          : evaluateOverlaySegment(startCol, endCol, ranges);

      if (!state.isActive()) {
        continue;
      }

      if (currentSegment != null && state.equals(currentState)) {
        currentSegment.toColumn(endCol);
      } else {
        if (currentSegment != null) {
          lineBuilder.columnRangesAdd(BulkPersistenceContext.buildColumnRange(currentSegment));
        }
        currentSegment = CoverageDashboardManager.coverageColumnRangeBuilder()
            .fromColumn(startCol)
            .toColumn(endCol)
            .hits(state.hits())
            .type(state.type());
        currentState = state;
      }
    }
    if (currentSegment != null) {
      lineBuilder.columnRangesAdd(BulkPersistenceContext.buildColumnRange(currentSegment));
    }
  }

  private SegmentState evaluateBaseSegment(int startCol, int endCol, List<CoverageColumnRangeBuilder> ranges) {
    boolean missedStatement = false;
    boolean isPartialBlock = false;
    boolean isActive = false;

    for (CoverageColumnRangeBuilder r : ranges) {
      if (r.getFromColumn() <= startCol && r.getToColumn() >= endCol) {
        isActive = true;
        if (r.getType() == ColumnRangeType.PARTIAL) {
          isPartialBlock = true;
        } else if (r.getType() == ColumnRangeType.STATEMENT) {
          if (r.getHits() == 0) {
            missedStatement = true;
          }
        }
      }
    }

    if (!isActive) {
      return new SegmentState(false, 0, null);
    }
    if (isPartialBlock) {
      return new SegmentState(true, 1, ColumnRangeType.PARTIAL);
    }
    if (missedStatement) {
      return new SegmentState(true, 0, ColumnRangeType.STATEMENT);
    }
    return new SegmentState(true, 1, ColumnRangeType.STATEMENT);
  }

  private SegmentState evaluateOverlaySegment(int startCol, int endCol, List<CoverageColumnRangeBuilder> ranges) {
    boolean missedBranch = false;
    boolean isActive = false;

    for (CoverageColumnRangeBuilder r : ranges) {
      if (r.getFromColumn() <= startCol && r.getToColumn() >= endCol) {
        isActive = true;
        if (r.getHits() == 0) {
          missedBranch = true;
        }
      }
    }

    if (!isActive) {
      return new SegmentState(false, 0, null);
    }
    if (missedBranch) {
      return new SegmentState(true, 0, ColumnRangeType.BRANCH);
    }
    return new SegmentState(true, 1, ColumnRangeType.BRANCH);
  }

  private void distributeRange(Range range, int hits, ColumnRangeType type, FileCoverageContext context) {
    if (!range.isValid()) {
      return;
    }
    // Branches only apply to the decision line, they do not apply to the entire range
    if (type == ColumnRangeType.BRANCH || range.startLine() == range.endLine()) {
      applyToLine(range.startLine(), range.startColumn(), range.endColumn(), hits, type, true, context);
      return;
    }
    // Only count line metrics once, subsequent lines for visual representation (statements only)
    applyToLine(range.startLine(), range.startColumn(), Integer.MAX_VALUE, hits, type, true, context);
    for (int line = range.startLine() + 1; line < range.endLine(); line++) {
      applyToLine(line, 0, Integer.MAX_VALUE, hits, type, false, context);
    }
    applyToLine(range.endLine(), 0, range.endColumn(), hits, type, false, context);
  }

  private void applyToLine(
      int lineNumber,
      int startCol,
      int endCol,
      int hits,
      ColumnRangeType type,
      boolean countLineMetrics,
      FileCoverageContext context) {

    MeasuredLineBuilder lineBuilder = context.getLineBuilder(lineNumber);
    context.addRawRange(lineNumber, startCol, endCol, hits, type);

    if (!countLineMetrics) {
      // Only add ranges for visual representation, avoid double counting
      return;
    }

    if (type == ColumnRangeType.STATEMENT) {
      if (hits > 0) {
        lineBuilder.coveredInstructions(lineBuilder.getCoveredInstructions() + 1);
      } else {
        lineBuilder.missedInstructions(lineBuilder.getMissedInstructions() + 1);
      }
    } else if (type == ColumnRangeType.BRANCH) {
      if (hits > 0) {
        lineBuilder.coveredBranches(lineBuilder.getCoveredBranches() + 1);
      } else {
        lineBuilder.missedBranches(lineBuilder.getMissedBranches() + 1);
      }
    }
  }

  private void finalizeLinesAndDeduplicate(FileCoverageContext context) {
    for (Map.Entry<Integer, MeasuredLineBuilder> entry : context.lines.entrySet()) {
      int lineNumber = entry.getKey();
      MeasuredLineBuilder lineBuilder = entry.getValue();
      List<CoverageColumnRangeBuilder> rawRanges = context.rawRangesPerLine.getOrDefault(lineNumber, List.of());
      deduplicateRanges(lineBuilder, rawRanges);
      context.metrics.addLine(lineBuilder);
    }
  }

  private void extractFunctionScopes(Map<String, FnData> fnMap, Map<String, Integer> fnHits, FileCoverageContext context) {
    for (Map.Entry<String, FnData> entry : fnMap.entrySet()) {
      FnData fnData = entry.getValue();
      Range effectiveScopeRange = fnData.getEffectiveRange();
      if (effectiveScopeRange == null || !effectiveScopeRange.isValid()) {
        continue;
      }

      int hits = fnHits.getOrDefault(entry.getKey(), 0);
      if (hits == 0) {
        context.uncoveredDeclarations.add(effectiveScopeRange);
      }

      CoverageMetrics scopeMetrics = BulkPersistenceContext.buildCoverageMetrics(
          CoverageDashboardManager.coverageMetricsBuilder()
              .coveredInstructions(0)
              .missedInstructions(0)
              .coveredBranches(0)
              .missedBranches(0)
              .coveredLines(0)
              .partialLines(0)
              .missedLines(0)
              .unmappedLines(0));

      context.scopes.add(BulkPersistenceContext.buildCoverageScope(
          CoverageDashboardManager.coverageScopeBuilder()
              .name(fnData.name() != null ? fnData.name() : "anonymous")
              .startLine(effectiveScopeRange.startLine())
              .startColumn(effectiveScopeRange.startColumn())
              .endLine(effectiveScopeRange.endLine())
              .endColumn(effectiveScopeRange.endColumn())
              .metrics(scopeMetrics)));
    }
  }

  private Set<Integer> findFullLineMissedBranchLines(
      String physicalPath,
      Map<String, BranchData> branchMap,
      Map<String, List<Integer>> branchHits) {
    List<Range> candidateMissedBranches = new ArrayList<>();
    for (Map.Entry<String, BranchData> entry : branchMap.entrySet()) {
      BranchData data = entry.getValue();
      List<Integer> hitsList = branchHits.getOrDefault(entry.getKey(), List.of(0));
      for (int i = 0; i < data.locations().size(); i++) {
        Range range = data.locations().get(i);
        int hits = i < hitsList.size() ? hitsList.get(i) : 0;
        if (hits == 0 && range != null && range.isValid() && range.startLine() == range.endLine()) {
          candidateMissedBranches.add(range);
        }
      }
    }
    if (candidateMissedBranches.isEmpty() || physicalPath == null || physicalPath.isBlank()) {
      return Set.of();
    }

    Path sourcePath;
    try {
      sourcePath = Path.of(physicalPath);
    } catch (Exception e) {
      return Set.of();
    }
    if (!Files.isRegularFile(sourcePath)) {
      return Set.of();
    }

    List<String> lines;
    try {
      lines = Files.readAllLines(sourcePath);
    } catch (IOException e) {
      return Set.of();
    }

    Set<Integer> result = new HashSet<>();
    for (Range range : candidateMissedBranches) {
      int lineIdx = range.startLine() - 1;
      if (lineIdx < 0 || lineIdx >= lines.size()) {
        continue;
      }
      String lineText = lines.get(lineIdx);
      int firstNonWs = 0;
      while (firstNonWs < lineText.length() && Character.isWhitespace(lineText.charAt(firstNonWs))) {
        firstNonWs++;
      }
      int lastNonWs = lineText.length();
      while (lastNonWs > firstNonWs && Character.isWhitespace(lineText.charAt(lastNonWs - 1))) {
        lastNonWs--;
      }
      if (firstNonWs < lastNonWs && range.startColumn() <= firstNonWs && range.endColumn() >= lastNonWs) {
        result.add(range.startLine());
      }
    }
    return result;
  }

  private void processStatements(
      Map<String, Range> statementMap,
      Map<String, Integer> statementHits,
      Set<Integer> fullLineMissedBranches,
      FileCoverageContext context) {
    for (Map.Entry<String, Range> entry : statementMap.entrySet()) {
      Range range = entry.getValue();
      int hits = statementHits.getOrDefault(entry.getKey(), 0);

      if (hits > 0 && (isInsideUncoveredDeclaration(range, context.uncoveredDeclarations)
          || (range.startLine() == range.endLine() && fullLineMissedBranches.contains(range.startLine())))) {
        hits = 0; // Dismiss enclosing-function hit on uncovered declaration or full-line untaken branch body
      }

      context.metrics.addInstruction(hits);
      distributeRange(range, hits, ColumnRangeType.STATEMENT, context);
    }
  }

  private void processBranches(Map<String, BranchData> branchMap, Map<String, List<Integer>> branchHits, FileCoverageContext context) {
    for (Map.Entry<String, BranchData> entry : branchMap.entrySet()) {
      BranchData data = entry.getValue();
      List<Integer> hitsList = branchHits.getOrDefault(entry.getKey(), List.of(0));

      boolean hasHits = false;
      boolean hasMiss = false;

      for (int i = 0; i < data.locations().size(); i++) {
        Range range = data.locations().get(i);
        int hits = i < hitsList.size() ? hitsList.get(i) : 0;

        // Skip phantom/empty branch ranges produced by C8 for implicit-else or non-covered short-circuits
        if (range == null || !range.isValid()) {
          continue;
        }

        if (hits > 0) {
          hasHits = true;
        } else {
          hasMiss = true;
        }

        context.metrics.addBranch(hits);
        distributeRange(range, hits, ColumnRangeType.BRANCH, context);
      }

      if (hasHits && hasMiss && data.loc() != null && data.loc().isValid()) {
        distributeRange(data.loc(), 0, ColumnRangeType.PARTIAL, context);
      }
    }
  }

  private boolean isInsideUncoveredDeclaration(Range range, List<Range> uncoveredDeclarations) {
    return uncoveredDeclarations.stream().anyMatch(range::isEnclosedIn);
  }

  private List<CoverageSourceFile> findUncoveredFiles(
      SourceMapCoverageMapper mapper,
      Path basePath,
      Path rootPath,
      List<CoverageSourceFile> alreadyParsedFiles) throws IOException {

    List<CoverageSourceFile> uncoveredFiles = new ArrayList<>();

    Set<String> existingPaths = alreadyParsedFiles.stream()
        .map(f -> f.getPhysicalPath().replace('\\', '/'))
        .collect(Collectors.toSet());

    Path buildDir = resolveBuildDir(basePath, rootPath);
    List<Path> targetDirs = new ArrayList<>();
    for (String target : List.of("gui2java2ts", "umlpJava2ts")) {
      Path inBuild = buildDir.resolve(target);
      if (Files.exists(inBuild) && Files.isDirectory(inBuild)) {
        targetDirs.add(inBuild);
      }
    }
    if (targetDirs.isEmpty()) {
      return uncoveredFiles;
    }
    for (Path targetDir : targetDirs) {
      Path relativeRoot = targetDir.getParent();

      try (Stream<Path> stream = Files.walk(targetDir)) {
        List<Path> tsFiles = stream
            .filter(Files::isRegularFile)
            .filter(p -> p.getFileName().toString().endsWith(".ts"))
            .filter(p -> !p.getFileName().toString().endsWith(".d.ts"))
            .toList();

        for (Path tsFile : tsFiles) {
          String relPath = relativeRoot.relativize(tsFile).toString().replace('\\', '/');
          String physicalPath = extractPhysicalPath(tsFile.toString(), rootPath);
          if (existingPaths.contains(physicalPath)) {
            continue;
          }
          uncoveredFiles.add(createZeroCoverageFile(mapper, tsFile, relPath, rootPath));
          existingPaths.add(relPath);
        }
      }
    }
    return uncoveredFiles;
  }

  private Path resolveBuildDir(Path basePath, Path rootPath) {
    Path fullBasePath = rootPath.resolve(basePath).toAbsolutePath().normalize();
    String appPath = fullBasePath.toString().replace('\\', '/').replaceFirst("/dist/client/browser/?$", "");
    Path appDir = Path.of(appPath);
    return appDir;
  }

  private CoverageSourceFile createZeroCoverageFile(
      SourceMapCoverageMapper mapper,
      Path tsFile,
      String relativePath,
      Path rootPath) throws IOException {

    String physicalPath = extractPhysicalPath(tsFile.toString(), rootPath);
    List<String> fileLines = Files.readAllLines(tsFile);

    List<MeasuredLine> lines = new ArrayList<>();
    int missedLines = 0;

    for (int i = 0; i < fileLines.size(); i++) {
      String lineText = fileLines.get(i);
      if (lineText.isBlank()) {
        continue;
      }
      int lineNum = i + 1;
      missedLines++;

      MeasuredLineBuilder lineBuilder = CoverageDashboardManager.measuredLineBuilder()
          .lineNumber(lineNum)
          .coveredInstructions(0)
          .missedInstructions(1)
          .coveredBranches(0)
          .missedBranches(0);

      lineBuilder.columnRangesAdd(BulkPersistenceContext.buildColumnRange(
          CoverageDashboardManager.coverageColumnRangeBuilder()
              .fromColumn(0)
              .toColumn(lineText.length())
              .hits(0)
              .type(ColumnRangeType.STATEMENT)));

      lines.add(BulkPersistenceContext.buildMeasuredLine(lineBuilder));
    }

    CoverageMetrics metrics = BulkPersistenceContext.buildCoverageMetrics(
        CoverageDashboardManager.coverageMetricsBuilder()
            .coveredInstructions(0)
            .missedInstructions(missedLines)
            .coveredBranches(0)
            .missedBranches(0)
            .coveredLines(0)
            .partialLines(0)
            .missedLines(missedLines)
            .unmappedLines(0));

    CoverageSourceFileBuilder fileBuilder = CoverageDashboardManager.coverageSourceFileBuilder()
        .path(relativePath)
        .name(extractFileName(tsFile))
        .physicalPath(physicalPath)
        .category(ArtifactCategory.GENERATED)
        .metrics(metrics);

    lines.forEach(fileBuilder::linesAdd);

    // Resolve upstream Java and FTL source files (they will inherit the 0% coverage)
    try {
      fileBuilder.addAllGeneratedBys(
          mapper.resolveGenerationSources(fileBuilder, rootPath.toAbsolutePath().normalize())
      );
    } catch (URISyntaxException e) {
      Log.error("Unable to resolve source-map for " + fileBuilder.getPath() + ": " + e.getMessage());
    }

    return BulkPersistenceContext.buildCoverageSourceFile(fileBuilder);
  }

  // --- Supporting Domain & State Classes ---

  private record Range(int startLine, int startColumn, int endLine, int endColumn) {
    public boolean isValid() {
      return startLine > 0 && endLine >= startLine;
    }

    public boolean isEnclosedIn(Range outer) {
      return this.startLine >= outer.startLine && this.endLine <= outer.endLine;
    }
  }

  private record FnData(String name, Range decl, Range loc) {
    /**
     * Resolves the primary range for this function scope.
     * Prefers declaration range, but falls back to execution body location (loc)
     * if the declaration is null or degenerate (common in arrow functions and expressions).
     */
    public Range getEffectiveRange() {
      // Span from the start of decl (or loc) to the end of loc
      int startLine = (decl != null && decl.isValid()) ? decl.startLine() : (loc != null ? loc.startLine() : 0);
      int startCol = (decl != null && decl.isValid()) ? decl.startColumn() : (loc != null ? loc.startColumn() : 0);
      int endLine = (loc != null && loc.isValid()) ? loc.endLine() : (decl != null ? decl.endLine() : 0);
      int endCol = (loc != null && loc.isValid()) ? loc.endColumn() : (decl != null ? decl.endColumn() : 0);

      if (startLine > 0 && endLine >= startLine) {
        return new Range(startLine, startCol, endLine, endCol);
      }
      return null;
    }
  }

  private record BranchData(Range loc, List<Range> locations) {
  }

  private record SegmentState(boolean isActive, int hits, ColumnRangeType type) {
  }

  private static class FileCoverageContext {
    final Map<Integer, MeasuredLineBuilder> lines = new HashMap<>();
    final Map<Integer, List<CoverageColumnRangeBuilder>> rawRangesPerLine = new HashMap<>();
    final List<Range> uncoveredDeclarations = new ArrayList<>();
    final Set<CoverageScope> scopes = new HashSet<>();
    final CoverageMetricsAccumulator metrics = new CoverageMetricsAccumulator();

    MeasuredLineBuilder getLineBuilder(int lineNumber) {
      return lines.computeIfAbsent(lineNumber, l -> CoverageDashboardManager.measuredLineBuilder()
          .lineNumber(l)
          .coveredInstructions(0)
          .missedInstructions(0)
          .coveredBranches(0)
          .missedBranches(0));
    }

    void addRawRange(int lineNumber, int startCol, int endCol, int hits, ColumnRangeType type) {
      rawRangesPerLine.computeIfAbsent(lineNumber, l -> new ArrayList<>())
          .add(CoverageDashboardManager.coverageColumnRangeBuilder()
              .fromColumn(startCol)
              .toColumn(endCol)
              .hits(hits)
              .type(type));
    }
  }

  private static class CoverageMetricsAccumulator {
    private int coveredInstructions;
    private int missedInstructions;
    private int coveredBranches;
    private int missedBranches;
    private int coveredLines;
    private int partialLines;
    private int missedLines;

    void addInstruction(int hits) {
      if (hits > 0) {
        coveredInstructions++;
      } else {
        missedInstructions++;
      }
    }

    void addBranch(int hits) {
      if (hits > 0) {
        coveredBranches++;
      } else {
        missedBranches++;
      }
    }

    void addLine(MeasuredLineBuilder lineBuilder) {
      int totalCovered = lineBuilder.getCoveredInstructions() + lineBuilder.getCoveredBranches();
      int totalMissed = lineBuilder.getMissedInstructions() + lineBuilder.getMissedBranches();

      if (totalCovered == 0 && totalMissed == 0) {
        // Line has no coverage measurements (e.g. intermediate visual-only range)
        return;
      }

      if (totalCovered > 0 && totalMissed > 0) {
        partialLines++;
      } else if (totalCovered > 0) {
        coveredLines++;
      } else {
        missedLines++;
      }
    }

    CoverageMetrics build() {
      return BulkPersistenceContext.buildCoverageMetrics(
          CoverageDashboardManager.coverageMetricsBuilder()
              .coveredInstructions(coveredInstructions)
              .missedInstructions(missedInstructions)
              .coveredBranches(coveredBranches)
              .missedBranches(missedBranches)
              .coveredLines(coveredLines)
              .partialLines(partialLines)
              .missedLines(missedLines)
              .unmappedLines(0));
    }
  }
}
