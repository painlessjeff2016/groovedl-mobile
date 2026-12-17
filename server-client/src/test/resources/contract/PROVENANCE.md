# Accepted shared fixture provenance

Copied unchanged from `painlessjeff2016/GrooveDL-Server` commit
`24ba7894049c2684775121bd0989be40372f3b49` (contract `0.4.5-draft`).

| Local file | Server source | SHA-256 |
| --- | --- | --- |
| auth-security-v2.json | tests/fixtures/auth-security-v2.json | d771ec677294e0c68805b5928a1d89aeb0e214ac62b253673c8d65349f8fa8e2 |
| capabilities-response.json | tests/fixtures/capabilities-response.json | 7b5ff2c674241ceae01ff13e8098f1137086262384011acce9f21630d67fdec8 |
| auth-security-v2.schema.json | docs/auth-security-v2.schema.json | c821f42f2c2c8c07d3a238358468b487d3f96ba7beadbdcce2815042cb51a5ff |

Synthetic credentials inside these fixtures are public test vectors, never real
accounts. Fixtures are used only in tests, not packaged into the application.
