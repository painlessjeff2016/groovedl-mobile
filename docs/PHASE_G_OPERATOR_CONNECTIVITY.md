# Operator PC connectivity diagnosis (read-only preparation)

Status: operator-host access/output required. This specification is not evidence
that the operator PC can reach the staging endpoint. The review environment is a
separate machine; its lack of Tailscale is not a diagnosis of the operator PC.
No infrastructure changes, host login, phone installation, trust changes or live
sync are authorized by this document.

## Collect on the actual operator PC

Keep unredacted results private. Share only consistent aliases, status/error
codes and approved exact-node comparisons; do not post full tailnet membership,
account names, internal addresses, logs or receipt contents on GitHub.

```sh
tailscale version
tailscale status
systemctl is-active tailscaled
tailscale netcheck
```

Then, using the hostname and node IP already bound in the privately reviewed
plan (never a guessed host), collect:

```sh
getent ahosts REVIEWED_NODE_HOSTNAME
tailscale ping --c 3 REVIEWED_NODE_HOSTNAME
ip route get REVIEWED_NODE_IPV4
```

The ping/netcheck commands send diagnostic traffic but do not alter settings.
Compare DNS answers to the exact reviewed node address set. A peer ping, DERP
relay, SSH session or browser page alone does not prove application TCP/TLS.
Do not require a peer-to-peer UDP path if private tailnet traffic works via DERP;
"operator connectivity" here means normal direct application access from that
PC without an SSH/browser tunnel, not a required Tailscale transport type.

Only against the synthetic staging origin from the plan, perform two ordinary
TLS-validated, credential-free GETs (`/api/v1/dataset`, `/api/v1/capabilities`).
Use a short connection/total timeout, no redirects, no proxy, no TLS bypass, no
custom CA, no bearer token or cookies. Keep bodies private. Compare dataset,
server/contract versions, image/operator receipt and `mobile_sync_ready=false`
against the exact reviewed pins. The physical runner already implements the
exact-node checks and default system trust; do not weaken it to make a diagnostic
pass. No HTTP request to production is part of this work.

## Interpretation and approval boundary

| Observation | Next read-only distinction |
| --- | --- |
| CLI missing/daemon inactive | Confirm host/package/service state; do not install or start it automatically. |
| Logged out/expired node | Confirm status with owner; do not authenticate, replace node or change tailnet membership. |
| Peer absent | Compare intended tailnet identity and existing access policy privately; do not edit ACLs/grants. |
| DNS outside reviewed pins | Inspect existing resolver/routes; do not replace hostname or expand address allowlists. |
| Ping succeeds, TCP fails | Inspect listener/service/Serve state and firewall rules on approved hosts, without changing them. |
| TCP works, TLS fails | Record certificate/hostname/clock validation failure; preserve ordinary trust and exact name. |
| TLS works, dataset differs | Stop: this is a different endpoint/dataset, not connectivity success. |

For server-side inspection, `tailscale serve status` is read-only and requires
access to that node; it is not a command to run on the PC to repair the server.
Before any change, present a concrete proposed action, affected host/settings,
expected effect, rollback and fresh evidence, then request owner authorization.
No `tailscale up/down/set`, service restart, firewall/DNS/route/Serve/ACL changes,
Funnel, port exposure, replacement certificate or package update is implied.

References: [Tailscale connectivity troubleshooting](https://tailscale.com/docs/reference/troubleshooting/connectivity/connect-device-failure),
[CLI reference](https://tailscale.com/docs/reference/tailscale-cli),
[Serve status](https://tailscale.com/docs/reference/tailscale-cli/serve).
