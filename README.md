# Forensight — Mobile Forensic Evidence Intelligence Platform

Forensight ingests mobile extraction files, preserves the originals with SHA-256 integrity checks, and turns their records into searchable, correlated, time-ordered evidence. Investigators curate that evidence into reviewed findings and reproducible reports.

> Correlations and AI-assisted output show how records relate. They do not establish identity, intent or wrongdoing. Hash verification shows that stored files are unchanged since import within this platform; on its own it does not establish legal admissibility.

## Features

| Area | What it does |
|---|---|
| **Evidence intake** | Upload `.xml`, `.ufdr` or `.zip` files to a case. The file type is checked from its content, not just its extension. SHA-256 is computed while streaming to read-only, content-addressed storage. Identical re-uploads are rejected. XML is parsed with XXE protection. Archives are read without extracting to disk, with size and entry limits. |
| **Processing monitor** | Imports run as background jobs with progress, a log and retry. Each import is a single all-or-nothing transaction, and duplicate records are skipped per device. Jobs interrupted by a server restart are marked for retry. |
| **Integrity & chain of custody** | Re-verify any file's hash on demand. Every receive, import, verify, download, view and export is written to an **append-only** audit log (a PostgreSQL trigger blocks UPDATE and DELETE). Each audit row is **SHA-256 hash-chained** to the previous one, and admins can verify the chain. |
| **Provenance** | Every record keeps its source file, its XPath-like location in that file, a record hash, the original timestamp text and the declared timezone. Normalized (derived) data is stored separately from the original record. |
| **Timeline** | UTC-ordered and filterable by device, type, entity and time range. Shows how each timestamp was derived (`EXACT`, `ASSUMED_UTC`, `DATE_ONLY`, `UNPARSEABLE`, `MISSING`). Flags future, post-seizure and implausible times, and the same message appearing on two devices with matching or conflicting times. Undated records are listed, not dropped. |
| **Correlation engine** | Deterministic, documented rules: communication records, address-book entries, identifiers seen on each device, identifiers shared between devices, the same communication captured on two devices, and time proximity to location records. Every relationship states its rule, whether it is **stated by records** or **inferred**, an explanation, and its supporting record IDs. Phone numbers are matched on their last 10 digits, and such merges are disclosed. |
| **Relationship explorer** | Interactive graph of people, numbers, accounts, locations, devices and, optionally, individual events. Supports search, type and basis filters, zoom, pan, focus with step-wise expansion, a detail panel with supporting records, and a list view. |
| **Evidence assistant** | Local question answering, summaries and entity extraction over case evidence. An optional Gemini narrator for the fictional workspace explains structured case and comparison facts with links back to the local evidence. If the AI service is down, a labelled local fallback is available. |
| **Evidence Contradiction & Investigation Hypothesis Engine** | Scans a case for conflicting location and call-duration records, links their source evidence, offers competing explanations and stores review history. |
| **Workspace** | Bookmarks, notes and findings. Each finding states its basis (verified fact, inference or AI-suggested) and links supporting records. Findings go through a review workflow, and authors cannot review their own work. A chronological narrative is built from the findings. |
| **Reports** | Built from a stored JSON snapshot plus its SHA-256, so they can be reproduced and checked for alteration. Sections cover case details, devices, evidence sources with hashes, an overview, findings (with AI content marked), key events, methodology, data-driven limitations and the audit trail. PDF export is rendered from the snapshot. |
| **Security** | JWT access tokens and rotating refresh tokens. Server-side role and case-assignment checks on every endpoint. Idle-session timeout is enforced by both browser and server. Maintenance mode is enforced. Accounts are disabled rather than deleted. Cases or devices holding evidence cannot be deleted. Errors never expose stack traces, SQL, tokens or evidence content. |

## Roles

Access is checked on the server for every request. A user can only reach a case's devices, evidence, timeline, relationships, assistant, workspace and reports if they can see the case itself.

| Role | Access |
|---|---|
| **Admin** | View and edit every case; manage users, platform settings and maintenance mode; view the audit log and verify its hash chain. |
| **Investigator** | Create cases and devices; view and edit only the cases they lead; upload evidence, run imports and write notes and findings; draft reports. |
| **Reviewer** | View every case read-only; review findings and reports written by others. |

## Typical workflow

1. **Create a case** and register the seized devices.
2. **Upload extraction files** (`.xml`, `.ufdr`, `.zip`) in the case's *Files & integrity* tab. Hashes are recorded at upload. Use **Batch import** to select up to 10 files, each up to 100 MB. Once processing settles, open a device pair under **Shared evidence** to inspect matching records from the selected reports.
3. **Watch the import** on the *Processing* page. Failed jobs can be retried.
4. **Explore** the records using evidence search, the timeline, the relationship explorer and the evidence assistant.
5. **Curate**: bookmark records, add notes and record findings with their supporting evidence.
6. **Review**: a reviewer accepts or rejects each finding.
7. **Report**: generate a snapshot report, check its hash and export the PDF.

## Architecture

```
frontend (React 19, Vite, TypeScript, Tailwind)  ──/api──▶  backend (Spring Boot 3.3, Java 21)  ──▶ PostgreSQL 16
                                                                 │  evidence files (read-only volume)
                                                                 └─▶ ai-service (FastAPI) ──(verified unbilled project)──▶ Gemini API
```

* Backend packages: `controller`, `service` (case access, ingestion, correlation, timeline, workspace, reports, assistant, audit), `ufdr` (secure parsing and extraction), `entity` and `repository` (JPA), with Flyway migrations `V1`–`V11`.
* AI service: `/health`, `/v1/config`, `/v1/assist` for local evidence retrieval and `/v1/narrative` for optional structured Gemini summaries.

* Frontend: feature folders under `src/features` (cases, devices, evidence, files, processing, timeline, relationships, assistant, workspace, reports, audit, users, settings), a shared UI kit in `src/components/ui`, and routes split per page.

### Project structure

```
.
├── backend/            Spring Boot API (src/main/java/com/forensics/platform, Flyway migrations in src/main/resources/db/migration)
├── ai-service/         FastAPI evidence assistant (app/services: extractive, llm, grounding)
├── frontend/           React + Vite single-page app, served by Nginx in Docker
├── datasets/samples/   Synthetic extraction files and the supported XML schema
├── docs/               API, architecture, installation and development notes
├── docker-compose.yml
└── .env.example        Every configurable setting with safe local defaults
```

## Documentation

| Document | Contents |
|---|---|
| [docs/API_DOCUMENTATION.md](docs/API_DOCUMENTATION.md) | REST endpoints |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | System design |
| [docs/INSTALLATION.md](docs/INSTALLATION.md) | Installation steps |
| [docs/DEVELOPMENT_GUIDELINES.md](docs/DEVELOPMENT_GUIDELINES.md) | Coding conventions |
| [datasets/samples/README.md](datasets/samples/README.md) | Supported XML schema and the sample files |

## Run with Docker

```bash
cp .env.example .env        # optional; set JWT_SECRET and passwords for anything beyond local use
docker compose up --build
```

| Service | URL |
|---|---|
| Web app | http://localhost:3000 |
| Backend API / Swagger | http://localhost:8080 · http://localhost:8080/swagger-ui.html |
| AI service | http://localhost:8000/health |

Original evidence files persist in the `evidence-data` volume and the database in `postgres-data`. Back up both together.

### Configuration

All settings are environment variables. [.env.example](.env.example) lists them all. These are the main ones:

| Variable | Default | Purpose |
|---|---|---|
| `JWT_SECRET` | development value | Token signing key. **Change it** for anything beyond local use (at least 64 characters). |
| `POSTGRES_PASSWORD` | `forensics` | Database password |
| `SEED_DEVELOPMENT_USERS` / `SEED_DEMO_CASES` | `true` | Create development accounts and demo cases. Set both to `false` outside development. |
| `UPLOAD_MAX_BYTES` | `104857600` (100 MB) | Maximum evidence upload size |
| `PROCESSING_WORKERS` | `2` | Number of parallel import jobs |
| `AI_MAX_RECORDS` | `150` | Maximum records the backend sends to the AI service per request |
| `GEMINI_KEY_RESOURCE`, `GEMINI_CREDENTIALS_HOST_FILE` | unset | Optional Gemini Copilot and summaries for the isolated fictional workspace |

## Test the Evidence Contradiction & Investigation Hypothesis Engine

1. Open a test case and go to **Files & integrity**. Upload [contradiction-handset.xml](datasets/samples/contradiction-handset.xml) and wait for the import to finish.
2. Open **Contradictions** and select **Rescan evidence**. The sample produces a location conflict near Coimbatore and a call-duration conflict (18 seconds versus 74 seconds).
3. Select a conflict and open both cited evidence records. Compare their UTC times, source references and suggested verification steps.
4. As an admin or the assigned investigator, save an **Investigating** review with a note. Refresh and confirm the review is still there. **Resolved** requires choosing a corroborated record and adding a note. Reviewers can read the history.

The engine runs locally. It flags exact-timestamp location observations from the same device within five minutes when, after allowing for both reported accuracy radii, they are at least 500 meters apart and imply more than 150 meters of travel per second. It flags calls with the same exact start time, device, directed participants and application label (including when both labels are missing) if the reported durations differ by more than five seconds. The scan evaluates up to 5,000 recently imported location and call records and displays up to 100 findings. The panel shows when either limit is reached. Each finding links the original source references and provides competing explanations for investigator verification.

## Local development

Requirements: JDK 21+ (tested with 21 in Docker and 25 locally), Maven 3.9, Node 20+, Python 3.12+.

```bash
# Backend — needs PostgreSQL on localhost:5432 (database/user/password: forensic_platform/forensics/forensics)
cd backend && mvn spring-boot:run

# Backend without Docker or a local PostgreSQL (embedded PostgreSQL 16, data in backend/target/dev-postgres)
cd backend && mvn test-compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
  -Dexec.mainClass=com.forensics.platform.dev.LocalDevServer -Dexec.classpathScope=test

# AI service
cd ai-service && python -m venv .venv && .venv/Scripts/activate   # source .venv/bin/activate on macOS/Linux
pip install -r requirements-dev.txt && uvicorn app.main:app --port 8000

# Frontend (proxies /api to localhost:8080)
cd frontend && npm install && npm run dev        # http://localhost:5173
```

Development accounts (created only when missing, and only with `SEED_DEVELOPMENT_USERS=true`): `admin / Admin@123`, `investigator / Investigator@123` (Aarav Sharma, leads the first three demo cases), `reviewer / Reviewer@123`, and `inv01`–`inv05 / Investigator@123`. Demo cases are labelled synthetic and contain no evidence. Import the files in `datasets/samples` to create real records.

### Gemini Copilot and summaries for the fictional workspace

Enable the Gemini overlay only on a separate workspace containing fictional data. For each Copilot prompt, Google receives the current question, up to two earlier questions from that case and up to five short case observations. Google may use free-tier request content to improve its products. The Copilot shows **Answered by Gemini** when Google returns a valid answer. If configuration is missing, Gemini is unavailable, or the shared cloud quota is reached, the Copilot shows the local answer.

Copilot can find imported records by artifact filename or by the original extraction filename when provenance is available. It searches indexed records within the selected case and gives references to review locally. Original archives and media stay in evidence storage.

If you have already confirmed that your Google project has billing disabled, the fictional workspace also supports a Copilot-only API key setup. Save the key in a private file outside the repository and set `GEMINI_API_KEY_HOST_FILE` to its absolute path in the ignored local `.env`. Google accepts the same key on paid and unpaid projects, so this setup relies on your confirmation and requires billing to remain disabled. The same model and app limits apply.

```powershell
docker compose -p forensight-investigations -f docker-compose.yml -f docker-compose.demo.yml -f docker-compose.gemini-key.yml up -d --build --wait
```

For automatic billing verification and Gemini summary buttons, create or use a dedicated Google Cloud project with no billing account. Enable Gemini Developer API, Cloud Billing API, and API Keys API. Configure a replacement Gemini key and a Google credentials JSON with read access on that same project (`resourcemanager.projects.get` and `apikeys.keys.getKeyString`). Store the credentials outside the repository. Set these values in the ignored local `.env`:

```dotenv
GEMINI_KEY_RESOURCE=projects/PROJECT_NUMBER/locations/global/keys/KEY_ID
GEMINI_CREDENTIALS_HOST_FILE=C:/private/google-billing-reader.json
```

```powershell
docker compose -p forensight-investigations -f docker-compose.yml -f docker-compose.demo.yml -f docker-compose.gemini.yml up -d --build --wait
```

The gateway checks that the key resource's project has no billing account before each uncached generation. It retrieves the key for that resource only after verification. No billing controls are changed. The model is fixed to Gemini 3.1 Flash-Lite. The gateway caps the isolated deployment at 3 requests per rolling minute and 40 per rolling 24 hours, limits prompt bytes and output tokens, caches identical aggregate summaries, and never retries generation or switches providers. Copilot prompts and replies are excluded from the Gemini cache. Provider quotas can be lower than these caps. A quota response pauses generation and shows local analysis.

Requests from the summary buttons contain a fixed set of fact codes and aggregate counts. The Copilot uses the opt-in conversation flow described above. The platform maps both kinds of references to clickable evidence locally. Keep the base Compose setup for cases containing real evidence.

## Compare cases in the relationship explorer

Choose a case and an optional comparison case on the **Relationships** page. The backend
authorizes each case before reading any records. The API accepts up to nine comparison cases,
with up to 2,500 records across the selected cases. The graph cites each supporting record.

A comparison opens with a case-to-case connection map and a summary. A signal lists supporting
records for each case. The summary groups exact identifiers and co-stored identifier pairs and
reports matching communications within two minutes as inferred. A comparison with no qualifying
signals shows an explicit empty result. Open **View full graph** to inspect the underlying entities
and relationships, including within-case links and approximate matches.

Full identifier matches are labelled separately from inferred matches. A possible identity
link requires two exact identifiers together in matching contact or account records. Phone
plus email scores 65 points. A service-scoped username plus email scores 40 points. Scores
describe matching attributes and are not probabilities. Lookalike phone suffixes, Wi-Fi
networks, contact names, and time proximity are useful leads and do not qualify for those
identity scores by themselves.

## Signed evidence integrity certificates

Set `EVIDENCE_SIGNING_PRIVATE_KEY` to a Base64-encoded Ed25519 PKCS#8 private key and
`EVIDENCE_SIGNING_PUBLIC_KEY` to its Base64-encoded X.509 SubjectPublicKeyInfo public key.
Keep the private key in your deployment secret store. Share the trusted public key separately.

In **Files & integrity**, select **Integrity certificate** to rerun the hash check and download the
signed JSON envelope. For offline verification, Base64-decode `payloadBase64` and
`signatureBase64`, check `keySha256` against the SHA-256 of the trusted public key's DER bytes,
then use that key to verify the signature over the exact decoded payload bytes with Ed25519.
Read the signed verification status to distinguish a match, mismatch, or missing file.
The signed audit entry ID and hash form a checkpoint for the retained audit chain.

The **Custody log** also accepts a receiving custodian and a handoff reference from case editors.
The entry records the handoff without moving the stored original or granting access to the recipient.

## Tests

There are 56 backend tests, 8 AI-service tests and 22 frontend tests.

```bash
cd backend && mvn test           # unit, MockMvc + H2 integration, and PostgreSQL 16 (embedded) migration tests
cd ai-service && python -m pytest
cd frontend && npm test && npm run build
docker compose config -q         # compose validation
```

## Database migrations

* `V10` adds evidence provenance columns, source files, processing jobs and logs, workspace tables, report snapshot columns, audit chain columns, and the append-only audit trigger.
* `V11` makes IMEI unique per case instead of globally.
* All statements are idempotent. Existing rows are preserved: older records get `timestamp_status = LEGACY_IMPORT` (or `MISSING`), and pre-chain audit rows are reported as legacy and unverifiable.
* **If your database already ran `V5` or `V9` before their recent edits** (columns added so fresh databases migrate cleanly), Flyway reports a checksum mismatch at startup. Run `flyway repair` once, or start once with `SPRING_FLYWAY_VALIDATE_ON_MIGRATE=false`, then remove the flag.

## Known limitations

* The importer supports the documented XML schema and common Cellebrite Physical Analyzer report fields. Unsupported artifact types and encrypted archives require a compatible export.
* Evidence and correlation analysis load a case's records into memory, which suits cases up to tens of thousands of records. Larger datasets would need streaming or database-side aggregation.
* The audit hash chain detects edits, deletions and reordering of chained rows, but not removal of the most recent rows (tail truncation) or changes by a database superuser who also recomputes the chain. Audit writes are serialized within one backend instance; multi-instance deployments would need a database-level lock.
* Tokens are stored in browser localStorage (existing design). Production deployments should use HTTPS, and ideally HttpOnly cookies.
* The PDF uses the standard PDF fonts, so characters outside Latin-1 render as `?`.
* Generative AI has been tested with a mocked client only; no live model call was made during development.
