package coverage;

import app.AppRouter;
import coverage.components.CoverageUtil;
import coveragedashboard.CoveragePerspective;
import coveragedashboard.CoverageReport;
import coveragedashboard.CoverageSourceFile;
import coveragedashboard.MergedCoverageReport;
import umlp.jsweet.extension.annotation.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

@Component
public class MergedCoverageDetails extends MergedCoverageDetailsTOP {

  public MergedCoverageDetails() {
    super();
    this.setActiveFiles(List.of());
  }

  @Override
  public Consumer<Void> backToOverview() {
    return $ -> AppRouter.navigateToCoverageDashboard();
  }

  @Override
  public String getTitle(MergedCoverageReport report) {
    return "Merged Coverage Details: " + report.getName()
        + " — " + CoverageUtil.formatPercentage(report.getCoverageIndex());
  }

  @Override
  public String getProvenanceText(MergedCoverageReport report) {
    List<String> names = new ArrayList<>();
    for (CoverageReport src : report.getSourceReportsList()) {
      names.add(src.getName());
    }
    return "Merged from: " + String.join(" + ", names);
  }

  @Override
  public String getRootDisplayName(CoveragePerspective perspective) {
    return "Merged perspective - " + perspective.getName();
  }

  @Override
  public String getPerspectiveSummary(CoveragePerspective perspective) {
    if (perspective == null || perspective.getRootModule() == null) {
      return "";
    }
    return CoverageUtil.formatMetricsSummary(perspective.getRootModule().getMetrics(), false);
  }

  @Override
  public Consumer<CoverageSourceFile> onFileSelect() {
    return file -> this.setActiveFiles(List.of(file));
  }

  @Override
  public Consumer<Void> onPerspectiveClicked(CoveragePerspective perspective) {
    return $ -> {
      this.setSelectedPerspective(perspective);
      this.setActiveFiles(List.of());
    };
  }

  @Override
  public Boolean isPerspectiveSelected(CoveragePerspective perspective, CoveragePerspective selectedPerspective) {
    return perspective != null && selectedPerspective != null
        && perspective.getName().equals(selectedPerspective.getName());
  }

  @Override
  public Optional<CoverageSourceFile> getBaseFile(List<CoverageSourceFile> activeFiles) {
    if (activeFiles == null || activeFiles.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(activeFiles.get(activeFiles.size() - 1));
  }
}
