# Forensight Modules 3 and 4

## Running and demonstrating

Run the following command from the project directory.

```powershell
docker compose up -d --build --wait
```

Open [Forensight on port 3000](http://localhost:3000). Sign in with an investigator assigned to the demonstration case, create or open a case, then upload the XML samples through **Files & integrity**. Import the Android and iPhone samples into the same case. Choose either module from the sidebar or follow the links from case and device details. To refresh previously imported evidence, select **Reprocess** beside the original file and inspect the resulting job.

- **Geospatial Investigation.** Click a location record to identify it on the map and open its original evidence. Switch to **Movement timeline** and use the playback controls. Set the minimum observations to 2 under **Frequently visited locations** to cluster the two nearby Android observations. Open **Co-occurrences** to see the two matches at the default 100 m / 15 minute thresholds. Use **Export locations** for CSV.
- **Communication Intelligence.** Change the device, date, application or direction to scope the counts and charts. Select a weekday/hour in the heatmap to inspect its underlying records. Open the shared relationship explorer to inspect graph nodes, edges and source records. Select an incident time from the timeline or set one on the incident panel. Run **Detect anomalies** to score the recent activity against earlier records. Open a finding, follow its linked evidence, and save an investigator decision. The original Android/iPhone samples have too little history for anomaly detection. The validation script creates a separate, clearly labeled synthetic history that does have enough coverage.
- **Reports.** Generate a report from a case. The saved snapshot and PDF include geospatial summaries, communication counts and patterns, and reviewed anomalies. The report preview opens the original evidence cited by the analytical findings.

## Implementation

### Geospatial Investigation

Both import paths retain original coordinates, time derivation, source and accuracy where available. A separate GPS timestamp can coexist with the artifact timestamp, which preserves communication chronology. Coordinate pairs are parsed from the same element. The dashboard shows case-scoped evidence, paginated points, device-specific colors, clustered markers, heatmaps, trails, visit overlays, and source/activity distributions.

Distances use Haversine over consecutive usable time observations. Weighted DBSCAN groups nearby observations by device and records distinct visit episodes using the gap threshold. Cross-device correlation prefilters candidates with a time window and spatial grid before calculating exact great-circle distance. Results expose both evidence records, their time and distance differences, and reported accuracy. Movement estimates and co-occurrences are investigative leads.

### Communication Intelligence

The communication query reads canonical evidence across devices in one authorized case and applies typed metadata or a legacy fallback where the source supports it. Sender, receiver, original identifier, application, direction and timestamps retain provenance. Normalized contact matching uses full identifiers. Java computes weighted relationships, degree and betweenness centrality, communities by deterministic label propagation, and shared contacts. The existing relationship explorer renders the resulting graph.

Behavioral analysis compares configurable recent and historical windows for volume, directions, contacts, call duration, application mix and recurring sequences. The incident panel compares activity and anomalies within configurable before/after windows. The Python service runs local, deterministic Scikit-learn Isolation Forest on historical UTC-day features where the baseline is sufficiently varied. A robust median-deviation check catches extreme observations and provides the fallback on smaller history. Java sends only feature fields and scoped contact aliases. PostgreSQL persists anomaly findings, evidence references and review history. A finding includes its strongest feature deviation, baseline, score, window and supporting evidence.

### Storage, integrity and performance

- V12 adds typed location source, accuracy and GPS timestamp fields, plus application, communication direction, duration and conversation metadata to canonical evidence.
- V13 adds a communication evidence index and the anomaly, evidence-link and review-history tables. V14 adds partial geospatial expression indexes. Existing evidence and audit IDs are retained.
- Reprocessing uses the preserved original file, verifies its SHA-256 digest, and matches existing rows by original source reference. It fills analytical metadata and imports additional supported records while keeping existing IDs, hashes and custody events. Ingestion runs through the processing queue.
- Geospatial source and count summaries and CSV operate across the matching query. Expensive geospatial calculations are bounded at 10,000 observations and co-occurrence candidate comparisons are bounded at 4 million. The UI shows when an analysis is truncated. The map plots up to 500 filter-matching records at a time, while the evidence table remains paginated.
- Graph and anomaly detection accept up to 50,000 matching records. Behavioral analysis accepts up to 100,000 timestamped rows. Large analyses can be narrowed by date or device. Reports show a bounded selection of clusters, patterns and reviewed anomalies.
- The bundled basemap works offline. External map tiles require explicit VITE_MAP_TILE_URL and VITE_MAP_TILE_ATTRIBUTION build settings because tile requests reveal the approximate map viewport to the provider. The anomaly path uses the local FastAPI service and does not use an external AI provider.

## New application endpoints

| Scope | Method and path |
| --- | --- |
| Geospatial, under /api/v1/cases/{caseId}/geospatial | GET /points, /movement, /clusters, /co-occurrences, /analytics, /export |
| Communications, under /api/v1/cases/{caseId}/communications | GET /records, /stats, /timeline, /contacts, /heatmap, /graph, /behavior, /incident, /anomalies, /anomalies/{id}/reviews, /export |
| Anomaly workflow | POST /api/v1/cases/{caseId}/communications/anomalies/detect and PATCH /api/v1/cases/{caseId}/communications/anomalies/{id} |
| Evidence reprocessing | POST /api/v1/evidence-files/{fileId}/reprocess |
| Internal FastAPI scoring | POST /v1/communication/anomalies |

## Source files

| Area | Added and changed files |
| --- | --- |
| Ingestion and normalization | EvidenceExtractor, XMLParser, UFDRService, EvidenceImportService, EvidenceNormalizationService, EvidenceFileService, EvidenceFileController, ProcessingJobService and their evidence/job entities and repositories |
| Geospatial backend | GeoController, GeoDtos, GeoRepository, GeoService and GeoAnalysis |
| Communication backend | CommunicationController, CommunicationDtos, CommunicationRepository, CommunicationAnomalyRepository, CommunicationService, CommunicationBehavior, CommunicationGraph and CorrelationEngine |
| AI service | ai-service/app/routers/communication.py, app/main.py and requirements.txt |
| Investigation UI | frontend/src/features/geospatial, communications and investigation, plus application routes, case/device details, reporting, timeline, dashboard, relationship explorer, file actions and job history |
| Reporting and dashboard | ReportService, ReportPdfRenderer, InvestigationReportDto, DashboardService and DashboardDtos |
| Migration and deployment | Flyway V12, V13 and V14, Docker Compose health checks and frontend map configuration |
| Tests and demonstration | GeoAnalysisTest, GeoApiIntegrationTest, CommunicationAnalysisTest, CommunicationApiIntegrationTest, EvidenceExtractorTest, EvidenceLifecycleIntegrationTest, PostgresMigrationIntegrationTest, test_communication.py, investigation.test.tsx and scripts/validate_investigation_modules.py |

## Dataset limitations

The repository samples are synthetic. The investigation module demonstrates the supported XML record schema and ZIP-based UFDR wrapper with report.xml. Proprietary Cellebrite report schemas and direct media EXIF extraction remain outside the supported workflow. Geotagged image and video locations come from reported XML metadata. A malformed or missing timestamp can preserve a location for inspection while excluding it from time-dependent matching. Case-wide behavioral findings require historical coverage. They reflect recorded activity and may be affected by the coverage of the source extracts.

## Validation results


The isolated Compose run used PostgreSQL 16 and the real Spring Boot, FastAPI and Nginx service chain. It imported the Android XML sample directly and the iPhone XML sample as report.xml inside a UFDR wrapper. Those two files produced 3 location observations from 2 devices and 9 communication records. A separate synthetic, 34-day activity fixture contributed 185 communication records, for a case total of 194. The original basic XML sample was also verified by the extractor regression tests.

| Check | Observed result |
| --- | --- |
| Automated tests | 76 Java tests, 27 frontend tests and 11 FastAPI tests passed. The frontend type check ran as part of the production build. |
| Geospatial | 3 points, 2 cross-device co-occurrences, and 1 cluster with the minimum set to 2. Device and photo filters, pagination, movement distance and CSV matched the source evidence. |
| Communication | 194 records. Verified graph weights and links, the activity heatmap, scoped records, incident windows, behavioral baseline, CSV and dashboard totals. |
| Machine learning | Isolation Forest scored the synthetic activity burst. The generated finding cited the corresponding records. Repeat detection reused the persisted finding. |
| Review and reporting | Submitted a Relevant decision, then saved a new note in the browser and reloaded it. Verified report digest, cited analysis, reviewed anomaly and PDF download. |
| Integrity and authorization | Duplicate upload returned HTTP 409. Reprocessing twice kept the original SHA-256 and evidence IDs. Another investigator received HTTP 403 for geospatial points, communication stats, review and reprocessing. |
| Restart | Stopped and brought the isolated services back. Verified evidence hashes, counts, the review decision and the existing report snapshot. |
| Browser | Verified sign-in, map selection, movement playback, density mode, communication graph selection, the heatmap drill-down, an anomaly review and the report analysis preview. Both pages fit a 390-pixel viewport without page-level horizontal scrolling. Browser error checks returned no entries in the workflows exercised. |
| Existing local deployment | Port 3000 responded through Nginx with all four services healthy. Flyway applied V12 through V14. The same data volumes retained 25 cases, 26 devices, 1,227 evidence records and 28 reports. Validation fixtures stayed in the isolated stack. |

Browser screenshots and the PDF were captured from the isolated synthetic case. The end-to-end script records the observed counts in synthetic-validation.json and saves the case report as synthetic-investigation-report.pdf. The capture set includes geospatial-co-occurrences.png, movement-playback.png, communication-overview.png, communication-heatmap.png, communication-network.png, communication-anomaly-review.png and report-analysis.png.

### Repeat the isolated validation

Run these commands from the project directory. Use the seeded investigator and second investigator names and development password documented in the repository for this isolated stack. The script reads credentials from the environment.

```powershell
$validationArgs = @('-p','forensight-analysis-check','-f','docker-compose.yml','-f','docker-compose.validation.yml')
docker compose @validationArgs up -d --build --wait
$env:FORENSIGHT_QA_INVESTIGATOR = 'investigator'
$env:FORENSIGHT_QA_OTHER_INVESTIGATOR = 'inv01'
$env:FORENSIGHT_QA_INVESTIGATOR_PASSWORD = '<seeded investigator password>'
python scripts/validate_investigation_modules.py --output .\module-validation
docker compose @validationArgs stop
docker compose @validationArgs up -d --wait
python scripts/validate_investigation_modules.py --output .\module-validation --verify-restart
```
