# Deploy the real Dispatch demo on a personal Linux VM

This deployment keeps the same Spring Boot API, PostgreSQL 18.1 and separate
Java worker processes. It is not a replay or a simulation. The public site is
an observation console for synthetic data; the operator uses a private SSH
tunnel to submit jobs, replay failures and control workers. No login system
is added to Dispatch.

## Requirements

- Personal Linux VM with Docker Engine and Compose, at least 2 vCPU, 4 GB RAM
  and 20 GB available disk. Oracle Always Free A1 (when capacity is available)
  is one possible host; verify free resource labels and quota before creating.
- A public DNS name resolving to the VM, with 80/443 reachable for Caddy HTTPS.
- Only SSH (preferably restricted to the operator's source IP), 80 and 443
  allowed by the cloud firewall. Never expose 5432 or 8080.

Clone this repo on the VM. In the repository root:

```bash
cp deploy/.env.example deploy/.env
chmod 600 deploy/.env
# Set DISPATCH_SITE_ADDRESS and a unique DISPATCH_DB_PASSWORD.
# Generate the latter locally on the VM: openssl rand -hex 32
docker compose --env-file deploy/.env -f deploy/compose.yml config --quiet
docker compose --env-file deploy/.env -f deploy/compose.yml up -d --build --scale worker=2
docker compose --env-file deploy/.env -f deploy/compose.yml ps
```

Open the configured HTTPS address for the public view. For operator actions:
```bash
ssh -N -L 8080:127.0.0.1:8080 YOUR_VM_USER@YOUR_VM
```
Open http://127.0.0.1:8080/ on the operator's computer. Submit only synthetic
jobs; job payload and event details are visible to public visitors. Pause one
worker and wait for another to claim its lease, then complete its attempt;
inspect the persisted history from the public view.

The gateway allows only specified read endpoints and static UI assets; it
rejects state-changing HTTP methods before requests reach the API. The public
console disables mutation controls and polls every five seconds. Database and
operator API are not published publicly. Request timeouts and bounded upstream
connections limit load; this small hobby deployment is not a hardened
multi-tenant production service. PostgreSQL and the TLS state are persisted.

## Verification

CI runs the same deployment shape with a disposable PostgreSQL database and
a local HTTP gateway (no external DNS or certificate issuance). It checks
public mutation rejection, worker reassignment, stale-result rejection,
persisted final state and the read-only browser console. A real cloud
deployment must additionally verify public TLS, VM firewall, restart/recovery,
and the actual external URL.

No cloud account or paid resource is created by this repository.
