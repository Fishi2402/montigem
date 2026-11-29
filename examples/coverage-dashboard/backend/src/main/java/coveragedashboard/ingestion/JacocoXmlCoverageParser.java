package coveragedashboard.ingestion;

import coveragedashboard.ArtifactCategory;
import coveragedashboard.CoverageDashboardManager;
import coveragedashboard.CoverageLine;
import coveragedashboard.CoverageMetrics;
import coveragedashboard.CoverageModule;
import coveragedashboard.CoveragePerspective;
import coveragedashboard.CoverageReport;
import coveragedashboard.CoverageReportBuilder;
import coveragedashboard.CoverageSourceFile;
import coveragedashboard.CoverageSourceFileBuilder;
import coveragedashboard.PerspectiveType;
import coveragedashboard.ReportType;
import coveragedashboard.util.CciCalculator;
import de.se_rwth.commons.logging.Log;

import javax.xml.namespace.QName;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.events.Attribute;
import javax.xml.stream.events.StartElement;
import javax.xml.stream.events.XMLEvent;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

class JacocoXmlCoverageParser implements CoverageReportParser {

  private final XMLInputFactory xmlFactory;
  private final CoverageModuleAggregator moduleAggregator;
  private final ReportType type;

  public JacocoXmlCoverageParser(ReportType type) {
    this.xmlFactory = XMLInputFactory.newInstance();

    this.xmlFactory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    this.xmlFactory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);

    this.moduleAggregator = new CoverageModuleAggregator();

    this.type = type;
  }

  @Override
  public CoverageReport parse(
      File artifactFile,
      String reportName,
      Path basePath,
      Path rootPath,
      Map<String, Double> perspectiveWeights) throws IOException {
    List<CoverageSourceFile> parsedFiles = new ArrayList<>();

    try (SourceMapCoverageMapper mapper = new SourceMapCoverageMapper();
         FileInputStream inputStream = new FileInputStream(artifactFile)) {
      XMLEventReader reader = xmlFactory.createXMLEventReader(inputStream);

      String currentPackage = "";
      String currentSourceFileName = null;

      int coveredInstructions = 0;
      int missedInstructions = 0;
      int coveredBranches = 0;
      int missedBranches = 0;
      int coveredLines = 0;
      int missedLines = 0;

      List<CoverageLine> currentLines = new ArrayList<>();

      while (reader.hasNext()) {
        XMLEvent event = reader.nextEvent();

        if (event.isStartElement()) {
          StartElement startElement = event.asStartElement();
          String elementName = startElement.getName().getLocalPart();
          if ("package".equals(elementName)) {
            Attribute nameAttribute = startElement.getAttributeByName(new QName("name"));
            if (nameAttribute != null) {
              currentPackage = nameAttribute.getValue();
            }
          } else if ("sourcefile".equals(elementName)) {
            Attribute nameAttribute = startElement.getAttributeByName(new QName("name"));
            if (nameAttribute != null) {
              currentSourceFileName = nameAttribute.getValue();
            }
            // new file, reset counters
            coveredInstructions = 0;
            missedInstructions = 0;
            coveredBranches = 0;
            missedBranches = 0;
            coveredLines = 0;
            missedLines = 0;
          } else if ("line".equals(elementName) && currentSourceFileName != null) {
            // individual line data
            int nr = getIntAttribute(startElement, "nr");
            int ci = getIntAttribute(startElement, "ci");
            int mi = getIntAttribute(startElement, "mi");
            int cb = getIntAttribute(startElement, "cb");
            int mb = getIntAttribute(startElement, "mb");

            CoverageLine line = BulkPersistenceContext.buildMeasuredLine(
                CoverageDashboardManager.measuredLineBuilder()
                    .lineNumber(nr)
                    .coveredInstructions(ci)
                    .missedInstructions(mi)
                    .coveredBranches(cb)
                    .missedBranches(mb));

            currentLines.add(line);

          } else if ("counter".equals(elementName) && currentSourceFileName != null) {
            // Aggregated file metrics
            Attribute typeAttribute = startElement.getAttributeByName(new QName("type"));
            if (typeAttribute != null) {
              String type = typeAttribute.getValue();
              int missed = getIntAttribute(startElement, "missed");
              int covered = getIntAttribute(startElement, "covered");
              switch (type) {
                case "INSTRUCTION":
                  missedInstructions = missed;
                  coveredInstructions = covered;
                  break;
                case "BRANCH":
                  missedBranches = missed;
                  coveredBranches = covered;
                  break;
                case "LINE":
                  missedLines = missed;
                  coveredLines = covered;
                  break;
              }
            }
          }
        } else if (event.isEndElement()) {
          String elementName = event.asEndElement().getName().getLocalPart();
          if ("sourcefile".equals(elementName) && currentSourceFileName != null) {
            String path = currentPackage.isEmpty()
                ? currentSourceFileName
                : currentPackage + "/" + currentSourceFileName;

            int unmappedLines = 0;
            if (currentLines.isEmpty()) {
              Path actualFilePath = basePath.resolve(path);
              int lineCount = 0;
              if (Files.isRegularFile(actualFilePath)) {
                try (Stream<String> linesStream = Files.lines(actualFilePath)) {
                  lineCount = (int) linesStream.count();
                } catch (Exception ignored) {
                }
              }
              if (lineCount == 0) {
                lineCount = 1;
              }
              unmappedLines = lineCount;
              for (int l = 1; l <= lineCount; l++) {
                currentLines.add(BulkPersistenceContext.buildUnmappedLine(
                    CoverageDashboardManager.unmappedLineBuilder().lineNumber(l)));
              }
            }

            CoverageMetrics fileMetrics = BulkPersistenceContext.buildCoverageMetrics(
                CoverageDashboardManager.coverageMetricsBuilder()
                    .coveredInstructions(coveredInstructions)
                    .missedInstructions(missedInstructions)
                    .coveredBranches(coveredBranches)
                    .missedBranches(missedBranches)
                    .coveredLines(coveredLines)
                    .partialLines(0)
                    .missedLines(missedLines)
                    .unmappedLines(unmappedLines));

            CoverageSourceFileBuilder sourceFileBuilder = CoverageDashboardManager.coverageSourceFileBuilder()
                .path(path)
                .name(currentSourceFileName)
                .physicalPath((basePath.resolve(path)).toString())
                .category(ArtifactCategory.GENERATED)
                .metrics(fileMetrics);

            for (CoverageLine parsedLine : currentLines) {
              sourceFileBuilder.linesAdd(parsedLine);
            }

            // Resolve source maps if available
            try {
              sourceFileBuilder.addAllGeneratedBys(
                  mapper.resolveGenerationSources(sourceFileBuilder, rootPath.toAbsolutePath().normalize())
              );
            } catch (Exception e) {
              Log.warn("Unable to resolve source map for " + sourceFileBuilder.getPath() + ": " + e.getMessage());
            }

            CoverageSourceFile sourceFile = BulkPersistenceContext.buildCoverageSourceFile(sourceFileBuilder);

            parsedFiles.add(sourceFile);
            currentSourceFileName = null; // Exit source file state
            currentLines.clear();
          } else if ("package".equals(elementName)) {
            currentPackage = "";
          }
        }
      }
    } catch (XMLStreamException ex) {
      throw new IOException("Expected valid XML format: " + ex.getMessage(), ex);
    }

    // Aggregate into modules
    CoverageModule rootModule = moduleAggregator.groupFilesInModules(parsedFiles);

    CoveragePerspective directPerspective = BulkPersistenceContext.buildCoveragePerspective(
        CoverageDashboardManager.coveragePerspectiveBuilder()
            .name("JAVA")
            .rootModule(rootModule)
            .type(PerspectiveType.MEASURED_ROOT)
            .coverageValue(CciCalculator.computeDirectPerspectiveCoverage(rootModule.getMetrics())));

    List<CoveragePerspective> aggregatedPerspectives = new ArrayList<>();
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

  private int getIntAttribute(StartElement element, String attributeName) {
    Attribute attribute = element.getAttributeByName(new QName(attributeName));
    if (attribute == null)
      return 0;
    try {
      return Integer.parseInt(attribute.getValue());
    } catch (NumberFormatException e) {
      return 0;
    }
  }
}
