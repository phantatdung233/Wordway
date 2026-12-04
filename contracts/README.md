# Wordway Shared Contracts

Canonical cross-stack schemas and API contracts (ADR-0005) shared by:

- `mobile/shared` (KMP `kotlinx.serialization`)
- `server/` (TypeScript Modular Monolith: `cloud`, `moments`, `admin-web`)
- `inference/` (Python GPU inference workers)

Canonical JSON Schemas (`Response`, `CardCandidate`, `PronunciationAssessment`), OpenAPI 3.1 specifications (`/api/cloud/v1`, `/api/moments/v1`), and golden valid/invalid validation fixtures are authored in Issue #13.
