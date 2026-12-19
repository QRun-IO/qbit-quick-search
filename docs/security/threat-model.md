# QBit Quick Search threat model

Release candidate 1.2.0 · [Release checklist](https://git.kof22.com/QRun-IO/qbit-quick-search/issues/98)

## What needs protection

Quick Search indexes configured QQQ records in OpenSearch and supplies candidate
matches for global search. The index can retain old values after a record, field
or table becomes inaccessible. A match alone must never establish access to the
record, its label, highlights or even its existence.

## Actors and data flow

```mermaid
flowchart LR
    Writer[QQQ writes and indexing jobs] --> Indexer[Configured field selection]
    Indexer --> Index[(OpenSearch)]
    User[Signed-in user] --> Query[Host and published catalogs]
    Query --> Index
    Index --> Candidates[Candidate IDs and highlights]
    Candidates --> Access[QQQ record and field checks]
    Access --> Results[Authorized search results]
    Operator[Diagnostic or index operator] --> Tools[Permission-checked admin actions]
    Tools --> Index
```

Only administrators should configure searchable fields, backend endpoints and
catalog aliases. The host controls index credentials. Treat search text, filter
values, document IDs and remote search responses as untrusted. Background tasks
can see more records than the person submitting a query.

## External interfaces

- The [QQQ search API and suggestions](../../README.md) accept search terms,
  table selection and paging. Apply caller limits to discovery and record data.
- Indexers and reconciliation jobs read source records and send selected values
  to OpenSearch. Restrict network access, use verified TLS and separate host
  and published catalog aliases. Protect index snapshots like the source data.
- Diagnostic views, failed events and reindex actions expose operational state.
  Keep debug and administrative grants separate. Restrict logs and retention.

## Threats by trust boundary

| Boundary | STRIDE category | Failure and impact | Control or verification |
| --- | --- | --- | --- |
| Host to search cluster | Spoofing | A substitute server receives indexed data. High. | Pin the configured endpoint, verify certificate trust and protect credentials. Prohibit development trust overrides in production. |
| Search response to host | Tampering | A malformed document ID maps a hit to a different table. High. | Check table, key and document shape together. Reject invalid responses in the [diagnostic checks](fuzzing.md). |
| Operator to index | Repudiation | A rebuild erases evidence of indexing failures. Medium. | Retain job identity, run outcomes and failed event records. Set retention to cover the investigation window. |
| Index to results | Information disclosure | A stale highlight or total reveals a hidden record. High. | Re-read candidate keys through authorized QQQ actions. Test revoked access, deleted records and redaction of diagnostic totals and highlights. |
| Query to cluster | Denial of service | Large searches or rebuilds saturate the cluster. High. | Bound candidate counts and paging. Configure connection timeouts, backoff and capacity for rebuilds. |
| Catalog to host | Elevation of privilege | A newly published table bypasses host record permissions. Critical. | Preserve host record security when combining providers. Verify catalog discovery, restricted users and revocation against the current application graph. |

## Residual risk and evidence

Indexing delays can make authorized records hard to find. Treat a search miss as
inconclusive and check the source record. A cluster administrator can read
indexed fields directly. Limit those fields and restrict cluster access.
Exercise stale and conflicting documents, revoked access and a newly published
table using the configured backend. Offline parser checks alone cannot establish
cluster behavior. Document any accepted risk in the release checklist. This
review grants none.

## Review log

| Date | Candidate | Reviewer | Scope |
| --- | --- | --- | --- |
| 2026-12-19 | [23b476f0](https://git.kof22.com/QRun-IO/qbit-quick-search/commit/23b476f05e12253b2acb7173cdc196750acd8dd0) | OpenAI Codex, automated review | Dynamic catalogs, candidate filtering and diagnostic disclosure. Maintainer assessment tracked in #98. |
