package coverage.components;

import coveragedashboard.CoverageDashboardManager;
import coveragedashboard.CoverageMetrics;
import coveragedashboard.CoverageModule;
import coveragedashboard.CoverageSourceFile;
import umlp.jsweet.extension.annotation.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

@Component
public class ModuleTreeView extends ModuleTreeViewTOP{

  private Long lastActiveFileId;
  private Long lastLoadedModuleId;
  private Boolean isExpanded;

  public ModuleTreeView(){
    super();
    this.isExpanded = false;
    this.lastActiveFileId = null;
    this.lastLoadedModuleId = null;
    this.setMetricsLoaded(false);
  }

  @Override
  public void setRootModule(CoverageModule rootModule) {
    super.setRootModule(rootModule);
    if (rootModule == null || (this.lastLoadedModuleId != null && !this.lastLoadedModuleId.equals(rootModule.getGemId()))) {
      this.lastLoadedModuleId = null;
      this.setMetricsLoaded(false);
    }
  }

  @Override
  public Consumer<Boolean> onNodeToggle(CoverageModule module){
    return expanded ->{
      this.isExpanded = expanded;
      if(expanded && module != null){
        loadMetricsForModule(module);
      }
    };
  }

  /**
   * Batch-loads {@link CoverageMetrics} for all direct child modules and files before revealing
   * children via {@code setMetricsLoaded(true)}. Without this gate, expanding a node mounts child
   * rows immediately and fires N individual {@code CoverageMetrics_get} calls before the batch
   * {@code LoadAllCoverageMetricsWithIDs} request is sent.
   */
  private void loadMetricsForModule(CoverageModule module) {
    if (module == null) {
      return;
    }
    if (this.lastLoadedModuleId != null && this.lastLoadedModuleId.equals(module.getGemId())) {
      this.setMetricsLoaded(true);
      return;
    }
    this.lastLoadedModuleId = module.getGemId();

    List<Long> metricsIds = new ArrayList<>();
    if (module.getSubModulesList() != null) {
      for (CoverageModule sub : module.getSubModulesList()) {
        if (sub != null && sub.getMetricsGem() != null) {
          metricsIds.add(sub.getMetricsGem().getGemId());
        }
      }
    }
    if (module.getSourceFilesList() != null) {
      for (CoverageSourceFile file : module.getSourceFilesList()) {
        if (file != null && file.getMetricsGem() != null) {
          metricsIds.add(file.getMetricsGem().getGemId());
        }
      }
    }
    if (!metricsIds.isEmpty()) {
      CoverageDashboardManager.loadAllCoverageMetricsWithIDs(metricsIds);
    }
    this.setMetricsLoaded(true);
  }

  @Override
  public String buildCurrentPath(String subModuleName){
    if(this.getCurrentPath().isEmpty())
      return subModuleName;
    return this.getCurrentPath() + "/" + subModuleName;
  }

  @Override
  public Boolean shouldBeExpanded(List<CoverageSourceFile> activeFiles){
    if(activeFiles == null || activeFiles.isEmpty()) {
      this.lastActiveFileId = null;
      return this.isExpanded;
    }

    CoverageSourceFile baseFile = activeFiles.get(0);
    Long currentFileId = baseFile.getGemId();


    if(this.lastActiveFileId != null & this.lastActiveFileId.equals(currentFileId))
      // No new file, do not try to expand automatically
      return this.isExpanded;

    // Check if we have to auto-expand
    String activeFilePath = baseFile.getPath().replace('\\', '/');
    if(activeFilePath.startsWith(this.getCurrentPath())){
      this.isExpanded = true;
      loadMetricsForModule(this.getRootModule());
    }
    return this.isExpanded;
  }

  @Override
  public Consumer<Void> onFileNodeClick(CoverageSourceFile file){
    return $->{
      this.getFileSelect().accept(file);
    };
  }

  @Override
  public String getCoveragePercent(CoverageMetrics metrics){
    boolean isRoot = this.isRootPerspective() != null && this.isRootPerspective();
    return CoverageUtil.formatCoverageWithCounts(metrics, isRoot);
  }

  @Override
  public String getFileDisplayName(CoverageSourceFile file, List<CoverageSourceFile> activeFiles){
    // Nothing selected so far
    if(activeFiles.isEmpty()){
      return file.getName();
    }
    CoverageSourceFile baseFile = activeFiles.get(0);
    if (baseFile != null && baseFile.getGemId() == file.getGemId() ) {
      String name = "▶ " + file.getName();
      // Add chain of active files for base-file
      for(CoverageSourceFile activeFile : activeFiles.stream().skip(1).toList()){
        if(activeFile != null && activeFile.getGemId() != file.getGemId()){
          name = name + "\n  ↳" + activeFile.getName();
        }
      }
      return name;
    }
    return file.getName();
  }

  @Override
  public String getCoverageColor(CoverageMetrics metrics){
    if(this.isRootPerspective() != null && this.isRootPerspective()){
      return CoverageUtil.getCoverageColor(metrics, CoverageUtil::calculateCoverageForInstructions);
    }else{
      return CoverageUtil.getCoverageColor(metrics, CoverageUtil::calculateCoverage);
    }
  }

}
