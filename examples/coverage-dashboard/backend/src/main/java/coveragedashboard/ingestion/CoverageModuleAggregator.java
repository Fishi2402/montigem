package coveragedashboard.ingestion;

import coveragedashboard.CoverageDashboardManager;
import coveragedashboard.CoverageLine;
import coveragedashboard.CoverageMetrics;
import coveragedashboard.CoverageModule;
import coveragedashboard.CoverageModuleBuilder;
import coveragedashboard.CoverageSourceFile;
import coveragedashboard.CoverageSourceFileBuilder;
import coveragedashboard.MeasuredLine;
import coveragedashboard.MeasuredLineBuilder;
import coveragedashboard.UnmappedLineBuilder;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

class CoverageModuleAggregator {

  private static final class ModuleNode {
    final String name;
    final List<CoverageSourceFile> files = new ArrayList<>();
    final Map<String, ModuleNode> children = new LinkedHashMap<>();

    ModuleNode(String name) {
      this.name = name;
    }
  }

  public CoverageModule groupFilesInModules(List<CoverageSourceFile> flatFiles){
    ModuleNode rootNode = new ModuleNode("");

    for(CoverageSourceFile file : flatFiles){
      Path path = Paths.get(file.getPath());
      Path parentPath = path.getParent();

      ModuleNode currentNode = rootNode;
      if(parentPath != null){
        for(int i = 0; i < parentPath.getNameCount(); i++){
          String name = parentPath.getName(i).toString();
          currentNode = currentNode.children.computeIfAbsent(name, ModuleNode::new);
        }
      }

      currentNode.files.add(file);
    }

    return materializeModuleTree(rootNode);
  }

  public CoverageModule groupDependentFilesByExtension(String extension, List<CoverageSourceFile> flatFiles){
    String cleanExt = extension.startsWith(".") ? extension.toLowerCase() : "." + extension.toLowerCase();
    return groupDependentFiles(file -> file.getName() != null
        && file.getName().toLowerCase().endsWith(cleanExt), flatFiles);
  }

  public CoverageModule groupDependentFiles(Predicate<CoverageSourceFile> filter, List<CoverageSourceFile> flatFiles){
    List<CoverageSourceFile> contributors = new ArrayList<>();
    for(CoverageSourceFile file : flatFiles){
      Set<CoverageSourceFile> visited = new HashSet<>();
      collectTransitiveGeneratedBy(file, filter, contributors, visited);
    }

    // Group them by their path
    Map<String, List<CoverageSourceFile>> groupedFiles = contributors.stream()
        .collect(Collectors.groupingBy(CoverageSourceFile::getPath));

    // Merge metrics for each of those files
    List<CoverageSourceFile> aggregatedFiles = groupedFiles.entrySet().stream()
        .map(entry -> mergeCoverageData(entry.getKey(), entry.getValue()))
        .collect(Collectors.toList());

    return this.groupFilesInModules(aggregatedFiles);
  }

  /**
   * Groups {@code flatFiles} by relative path, merges duplicate files using line-by-line logical OR,
   * and organizes the merged files into a hierarchical {@link CoverageModule} tree.
   */
  public CoverageModule mergeFilesInModules(List<CoverageSourceFile> flatFiles) {
    if (flatFiles == null || flatFiles.isEmpty()) {
      return getEmptyModule("");
    }
    Map<String, List<CoverageSourceFile>> groupedFiles = flatFiles.stream()
        .collect(Collectors.groupingBy(CoverageSourceFile::getPath));

    List<CoverageSourceFile> mergedFiles = groupedFiles.entrySet().stream()
        .map(entry -> mergeCoverageData(entry.getKey(), entry.getValue()))
        .collect(Collectors.toList());

    return this.groupFilesInModules(mergedFiles);
  }

  private void collectTransitiveGeneratedBy(
      CoverageSourceFile file,
      Predicate<CoverageSourceFile> filter,
      List<CoverageSourceFile> result,
      Set<CoverageSourceFile> visited){
    if(file == null || file.getGeneratedByList() == null){
      return;
    }
    for(CoverageSourceFile gen : file.getGeneratedByList()){
      if(gen != null && visited.add(gen)){
        if(filter.test(gen)){
          result.add(gen);
        }
        collectTransitiveGeneratedBy(gen, filter, result, visited);
      }
    }
  }

  private CoverageSourceFile mergeCoverageData(String path, List<CoverageSourceFile> files){
    CoverageSourceFileBuilder mergedBuilder = CoverageDashboardManager.coverageSourceFileBuilder();
    mergedBuilder.setPath(path);
    mergedBuilder.setName(files.get(0).getName());
    mergedBuilder.setPhysicalPath(files.get(0).getPhysicalPath());
    mergedBuilder.setCategory(files.get(0).getCategory());

    // Now line-by-line, is covered if at least one of the source files covers it
    Map<Integer, MeasuredLineBuilder> mergedLinesBuilder = new HashMap<>();
    Map<Integer, UnmappedLineBuilder> unmappedLinesBuilder = new HashMap<>();
    for(CoverageSourceFile file : files){
      for(CoverageLine line : file.getLinesList()){
        int num = line.getLineNumber();

        if(line instanceof MeasuredLine measuredLine){
          // Check if there is already any known information for this
          MeasuredLineBuilder builder = mergedLinesBuilder.get(num);
          if(builder == null){
            builder = CoverageDashboardManager.measuredLineBuilder()
                .lineNumber(num)
                .coveredInstructions(measuredLine.getCoveredInstructions())
                .missedInstructions(measuredLine.getMissedInstructions())
                .coveredBranches(measuredLine.getCoveredBranches())
                .missedBranches(measuredLine.getMissedBranches());
            mergedLinesBuilder.put(num, builder);
          }else{
            // 3-state OR-merge lattice: MISSED (0) < PARTIAL (1) < COVERED (2)
            boolean prevCovered = builder.getCoveredInstructions() > 0 || builder.getCoveredBranches() > 0;
            boolean prevMissed = builder.getMissedInstructions() > 0 || builder.getMissedBranches() > 0;
            boolean nowCovered = measuredLine.getCoveredInstructions() > 0 || measuredLine.getCoveredBranches() > 0;
            boolean nowMissed = measuredLine.getMissedInstructions() > 0 || measuredLine.getMissedBranches() > 0;

            int prevState = (prevCovered && prevMissed) ? 1 : (prevCovered ? 2 : (prevMissed ? 0 : -1));
            int nowState = (nowCovered && nowMissed) ? 1 : (nowCovered ? 2 : (nowMissed ? 0 : -1));
            int mergedState = Math.max(prevState, nowState);

            if (mergedState == 2) {
              builder.coveredInstructions(1);
              builder.missedInstructions(0);
              builder.coveredBranches(0);
              builder.missedBranches(0);
            } else if (mergedState == 1) {
              builder.coveredInstructions(1);
              builder.missedInstructions(1);
              builder.coveredBranches(0);
              builder.missedBranches(0);
            } else if (mergedState == 0) {
              builder.coveredInstructions(0);
              builder.missedInstructions(1);
              builder.coveredBranches(0);
              builder.missedBranches(0);
            }
          }

          // Remove unmapped information
          unmappedLinesBuilder.remove(num);
        }else{
          // If the line is not a MeasuredLine, it's an unmapped line
          unmappedLinesBuilder.putIfAbsent(num, CoverageDashboardManager
              .unmappedLineBuilder().lineNumber(num));
        }
      }
    }
    Set<CoverageLine> mergedLines = new HashSet<>();
    for(MeasuredLineBuilder lineBuilder : mergedLinesBuilder.values()){
      mergedLines.add(BulkPersistenceContext.buildMeasuredLine(lineBuilder));
    }
    for(UnmappedLineBuilder builder : unmappedLinesBuilder.values()){
      mergedLines.add(BulkPersistenceContext.buildUnmappedLine(builder));
    }

    CoverageMetrics metrics = calculateMetrics(mergedLines);
    mergedBuilder.metrics(metrics);
    mergedBuilder.lines(mergedLines);
    return BulkPersistenceContext.buildCoverageSourceFile(mergedBuilder);
  }

  private CoverageMetrics calculateMetrics(Set<CoverageLine> lines){
    int coveredInstructions = 0;
    int missedInstructions = 0;
    int coveredBranches = 0;
    int missedBranches = 0;
    int coveredLines = 0;
    int partialLines = 0;
    int missedLines = 0;
    int unmappedLines = 0;

    for (CoverageLine line : lines) {
      if(line instanceof MeasuredLine measuredLine) {
        coveredInstructions += measuredLine.getCoveredInstructions();
        missedInstructions += measuredLine.getMissedInstructions();

        coveredBranches += measuredLine.getCoveredBranches();
        missedBranches += measuredLine.getMissedBranches();

        int cov = measuredLine.getCoveredInstructions() + measuredLine.getCoveredBranches();
        int miss = measuredLine.getMissedInstructions() + measuredLine.getMissedBranches();
        if (cov > 0 && miss > 0) {
          partialLines++;
        } else if (cov > 0) {
          coveredLines++;
        } else {
          missedLines++;
        }
      }else{
        unmappedLines++;
      }
    }

    return BulkPersistenceContext.buildCoverageMetrics(
        CoverageDashboardManager.coverageMetricsBuilder()
            .coveredInstructions(coveredInstructions)
            .missedInstructions(missedInstructions)
            .coveredBranches(coveredBranches)
            .missedBranches(missedBranches)
            .coveredLines(coveredLines)
            .partialLines(partialLines)
            .missedLines(missedLines)
            .unmappedLines(unmappedLines));
  }

  private CoverageModule materializeModuleTree(ModuleNode node){
    int coveredInstructions = 0;
    int missedInstructions = 0;
    int coveredBranches = 0;
    int missedBranches = 0;
    int coveredLines = 0;
    int partialLines = 0;
    int missedLines = 0;
    int unmappedLines = 0;

    List<CoverageModule> builtSubModules = new ArrayList<>(node.children.size());
    for(ModuleNode child : node.children.values()){
      CoverageModule subModule = materializeModuleTree(child);
      builtSubModules.add(subModule);
      CoverageMetrics subMetrics = subModule.getMetrics();
      coveredInstructions += subMetrics.getCoveredInstructions();
      missedInstructions += subMetrics.getMissedInstructions();
      coveredBranches += subMetrics.getCoveredBranches();
      missedBranches += subMetrics.getMissedBranches();
      partialLines += subMetrics.getPartialLines();
      coveredLines += subMetrics.getCoveredLines();
      missedLines += subMetrics.getMissedLines();
      unmappedLines += subMetrics.getUnmappedLines();
    }

    for(CoverageSourceFile file : node.files){
      CoverageMetrics fileMetrics = file.getMetrics();
      coveredInstructions += fileMetrics.getCoveredInstructions();
      missedInstructions += fileMetrics.getMissedInstructions();
      coveredBranches += fileMetrics.getCoveredBranches();
      missedBranches += fileMetrics.getMissedBranches();
      coveredLines += fileMetrics.getCoveredLines();
      partialLines += fileMetrics.getPartialLines();
      missedLines += fileMetrics.getMissedLines();
      unmappedLines += fileMetrics.getUnmappedLines();
    }

    CoverageMetrics moduleMetrics = BulkPersistenceContext.buildCoverageMetrics(
        CoverageDashboardManager.coverageMetricsBuilder()
            .coveredInstructions(coveredInstructions)
            .missedInstructions(missedInstructions)
            .coveredBranches(coveredBranches)
            .missedBranches(missedBranches)
            .coveredLines(coveredLines)
            .partialLines(partialLines)
            .missedLines(missedLines)
            .unmappedLines(unmappedLines));

    CoverageModuleBuilder moduleBuilder = CoverageDashboardManager.coverageModuleBuilder()
        .name(node.name)
        .metrics(moduleMetrics);

    for(CoverageSourceFile file : node.files){
      moduleBuilder.sourceFilesAdd(file);
    }
    for(CoverageModule subModule : builtSubModules){
      moduleBuilder.subModulesAdd(subModule);
    }

    return BulkPersistenceContext.buildCoverageModule(moduleBuilder);
  }

  private CoverageModule getEmptyModule(String name){
    CoverageMetrics emptyMetrics = BulkPersistenceContext.buildCoverageMetrics(
        CoverageDashboardManager.coverageMetricsBuilder()
            .coveredInstructions(0)
            .missedInstructions(0)
            .coveredBranches(0)
            .missedBranches(0)
            .coveredLines(0)
            .partialLines(0)
            .missedLines(0)
            .unmappedLines(0));
    return BulkPersistenceContext.buildCoverageModule(
        CoverageDashboardManager.coverageModuleBuilder()
            .name(name)
            .metrics(emptyMetrics));
  }


}
