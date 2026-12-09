# Coimbatore investigations

Open [Forensight](http://localhost:3000) and sign in as Aarav Sharma (username `investigator`). All investigations and supporting records are fictional. Coordinates are near actual Coimbatore neighbourhoods and are illustrative. They identify no actual incident or premises.

| Case | Handsets | Communication records | Location observations | Archived images |
| --- | ---: | ---: | ---: | ---: |
| CBR-26-014 · R.S. Puram Bank Robbery | 4 | 191 | 25 | 1 |
| CBH-26-021 · Peelamedu Homicide Investigation | 3 | 172 | 19 | 1 |
| CBN-26-033 · Singanallur Narcotics Network Inquiry | 3 | 172 | 20 | 2 |
| CBD-26-041 · Ganapathy Handset Recovery | 2 | 154 | 12 | 0 |

## Walk through the investigations

- **R.S. Puram**. Open **Relationships** to show cited matches across the four handsets. Run **Files & integrity → Verify hash**, then open the custody log for the intake handoff.
- **Peelamedu**. Open **Timeline** and compare the meeting messages, call activity, and location evidence at about 20:26 IST on 15 November. In **Assistant**, ask what supports the meeting time and what remains uncertain.
- **Singanallur**. Open **Geospatial Investigation → Frequently visited locations** and **Co-occurrences**. Open a photographic record and select **Preview archived image**. In **Communication Intelligence**, inspect the network, compare activity around 17:18 IST on 22 November, and inspect the reviewed anomaly. The report includes the reviewed finding and source records.
- **Ganapathy**. In **Relationships**, compare this case with **Singanallur Narcotics Network Inquiry**. The connection map shows a single shared identifier. Open the missed-call record on the Ganapathy side and the supporting records on the Singanallur side. Compare Ganapathy with R.S. Puram to show the empty result.

## Start and re-create

Use the dedicated Compose project name below. It assigns this workspace its own PostgreSQL and original-evidence volumes. Keep the regular workspace on a different port, such as 13001. Configure `FORENSIGHT_DEMO_JWT_SECRET` with at least 32 bytes of randomness in the local ignored `.env` file. The existing seeded development accounts are listed in the [setup instructions](../README.md).

```powershell
$stack = @('-p', 'forensight-investigations', '-f', 'docker-compose.yml', '-f', 'docker-compose.demo.yml')
docker compose @stack up -d --build --wait
$env:FORENSIGHT_QA_INVESTIGATOR_PASSWORD = '<development investigator password>'
$env:FORENSIGHT_QA_ADMIN_PASSWORD = '<development administrator password>'
python scripts/seed_investigation_demo.py --output "$env:TEMP/forensight-investigations-verified.json"
```

The script accepts a fresh workspace or an existing copy of this fixture. It refuses to seed a workspace with other case numbers. It imports the XML and UFDR originals through the normal intake workflow and verifies hashes, exact and inferred relationship links, geospatial and communication records, archived image bytes, report snapshots, Assistant citations and cross-account access. Source archives include the PNG files under `media/`, and the evidence drawer can preview the PNG directly.

The isolated workspace enables [OpenStreetMap tile attribution](https://www.openstreetmap.org/copyright) and an online street basemap. With no network access, Forensight still shows the evidence markers, coordinates, and device trails on its offline layer.
