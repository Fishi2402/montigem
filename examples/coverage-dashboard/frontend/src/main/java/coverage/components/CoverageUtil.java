package coverage.components;

import coveragedashboard.CoverageMetrics;

import java.util.function.Function;

public final class CoverageUtil {

  private CoverageUtil(){
  }

  public static double calculateCoverage(CoverageMetrics metrics){
    double covered = metrics.getCoveredLines() + 0.5 * metrics.getPartialLines();
    int total = metrics.getCoveredLines() + metrics.getMissedLines() + metrics.getPartialLines();
    if (total == 0) {
      return 0;
    }
    double coverage = covered / total;
    return Math.round(coverage * 10000.0) / 100.0;
  }

  public static double calculateCoverageForInstructions(CoverageMetrics metrics){
    int covered = metrics.getCoveredInstructions();
    int total = metrics.getCoveredInstructions() + metrics.getMissedInstructions();
    if (total == 0) {
      return 0;
    }
    double coverage = (double) covered / total;
    return Math.round(coverage * 10000.0) / 100.0;
  }

  public static double calculateBranchCoverage(CoverageMetrics metrics) {
    if (metrics == null) {
      return 0;
    }
    int covered = metrics.getCoveredBranches();
    int total = covered + metrics.getMissedBranches();
    if (total == 0) {
      return 0;
    }
    return Math.round(((double) covered / total) * 10000.0) / 100.0;
  }

  public static boolean isUnmappedOnly(CoverageMetrics metrics) {
    if (metrics == null) {
      return false;
    }
    int measuredLines = metrics.getCoveredLines() + metrics.getPartialLines() + metrics.getMissedLines();
    int measuredInstr = metrics.getCoveredInstructions() + metrics.getMissedInstructions();
    return measuredLines == 0 && measuredInstr == 0 && metrics.getUnmappedLines() > 0;
  }

  public static String formatCoverageWithCounts(CoverageMetrics metrics, boolean instructionBased) {
    if (metrics == null) {
      return "0%";
    }
    if (isUnmappedOnly(metrics)) {
      return "N/A";
    }
    if (instructionBased) {
      int cov = metrics.getCoveredInstructions();
      int total = cov + metrics.getMissedInstructions();
      String pct = getCoveragePercentage(metrics, CoverageUtil::calculateCoverageForInstructions);
      return pct + " (" + cov + "/" + total + ")";
    }
    int cov = metrics.getCoveredLines();
    int part = metrics.getPartialLines();
    int miss = metrics.getMissedLines();
    int total = cov + part + miss;
    String pct = getCoveragePercentage(metrics, CoverageUtil::calculateCoverage);
    return pct + " (" + (cov + part) + "/" + total + ")";
  }

  public static String formatMetricsSummary(CoverageMetrics metrics, boolean includeInstructions) {
    if (metrics == null) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    if (includeInstructions) {
      int covInstr = metrics.getCoveredInstructions();
      int totalInstr = covInstr + metrics.getMissedInstructions();
      if (totalInstr > 0) {
        sb.append("Instr: ").append(covInstr).append("/").append(totalInstr)
          .append(" (").append(calculateCoverageForInstructions(metrics)).append("%) | ");
      }
    }

    int cov = metrics.getCoveredLines();
    int part = metrics.getPartialLines();
    int miss = metrics.getMissedLines();
    int unmapped = metrics.getUnmappedLines();
    int totalLines = cov + part + miss;

    sb.append("Lines: ").append(cov).append(" cov");
    if (part > 0) {
      sb.append(" · ").append(part).append(" part");
    }
    sb.append(" · ").append(miss).append(" miss (").append(totalLines).append(")");
    if (unmapped > 0) {
      sb.append(" · ").append(unmapped).append(" unmapped");
    }

    int covBr = metrics.getCoveredBranches();
    int totalBr = covBr + metrics.getMissedBranches();
    if (totalBr > 0) {
      sb.append(" | Branches: ").append(covBr).append("/").append(totalBr)
        .append(" (").append(calculateBranchCoverage(metrics)).append("%)");
    }
    return sb.toString();
  }

  public static String getCoveragePercentage(CoverageMetrics metrics, Function<CoverageMetrics, Double> coverageCalculator){
    double coverage = coverageCalculator.apply(metrics);
    return coverage + "%";
  }

  public static String formatPercentage(double ratio) {
    double pct = Math.round(ratio * 10000.0) / 100.0;
    return pct + "%";
  }

  public static String getColorForRatio(double ratio) {
    double pct = ratio * 100.0;
    if (pct < 50) {
      return "#cf222e";
    } else if (pct < 80) {
      return "#8a5c00";
    }
    return "#1a7f37";
  }

  public static String getCoverageColor(CoverageMetrics metrics, Function<CoverageMetrics, Double> coverageCalculator) {
    if (isUnmappedOnly(metrics)) {
      return "#6e6e73";
    }
    double coverage = coverageCalculator.apply(metrics);
    if(coverage < 50){
      return "#cf222e";
    }else if(coverage < 80){
      return "#8a5c00";
    }
    return "#1a7f37";
  }
}
