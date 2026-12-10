package coverage.components;

import app.AppRouter;
import coveragedashboard.CoveragePerspective;
import coveragedashboard.CoverageReport;
import coveragedashboard.MergedCoverageReport;
import umlp.jsweet.extension.annotation.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

@Component
public class MergedReportOverview extends MergedReportOverviewTOP {

  public MergedReportOverview() {
    super();
  }

  @Override
  public String getReportTitle(MergedCoverageReport report) {
    return report.getName() + " — " + CoverageUtil.formatPercentage(report.getCoverageIndex());
  }

  @Override
  public String getProvenanceText(MergedCoverageReport report) {
    List<String> names = new ArrayList<>();
    for (CoverageReport src : report.getSourceReportsList()) {
      names.add(src.getName());
    }
    return "Merged from: " + String.join(" + ", names) + " (replaces individual suites in Run CCI)";
  }

  @Override
  public String getPerspectiveTitle(CoveragePerspective perspective) {
    return "Merged " + perspective.getName() + " — " + CoverageUtil.formatPercentage(perspective.getCoverageValue());
  }

  @Override
  public Consumer<Void> showDetails(MergedCoverageReport report) {
    return $ -> {
      if (!report.getPerspectivesList().isEmpty()) {
        CoveragePerspective first = report.getPerspectives(0);
        AppRouter.navigateToCoverageMergedCoverageDetails(report.getGemId(), first.getGemId());
      }
    };
  }
}
