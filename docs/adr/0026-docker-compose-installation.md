# ADR-0026: Docker Compose for a small installation

- **Status:** Accepted (2026-12-29)
- **Date:** 2026-12-29

## Context
ADR-0004 and NFR-16 promise that a company can run OrgAsk itself. Until now that meant starting four programs by hand,
and the guides keep SpiceDB and Temporal in memory: after a restart every question fails (#41). A small company should
need one machine with Docker and two commands.

## Decision
**1. One `compose.yaml` starts four programs:** OrgAsk, Postgres, SpiceDB and Temporal. SpiceDB and Temporal keep their
data in the same Postgres server, each in its own database. Three one-off containers bring the tables of SpiceDB and
Temporal up to date and create Temporal's namespace. They run before every start and do nothing when all is current.

**2. A `Dockerfile` builds the image.** `docs/architecture.md` left Jib or Buildpacks open. Both run inside Gradle, so the
machine would need Java. With a Dockerfile it only needs Docker, and we need no new dependency. Until the first release,
Compose builds the image; we don't publish one.

**3. Nothing opens a port.** OrgAsk connects out to Slack and to the model provider. `compose.dev.yaml` opens the REST API
on this machine only, and turns on the identity headers, which are for development.

**4. Only OrgAsk reaches the internet.** The other three are on an internal network with no way out. That enforces "no
telemetry" (NFR-16) even when an update of theirs adds some. We also turn off what they send by default: SpiceDB's
telemetry and release check, and Temporal's daily version check.

**5. Passwords are random, and there are no default ones.** `deploy/init-env.sh` writes them into `.env` and leaves existing
values alone. Without them Compose stops and names the script.

**6. No program is a database superuser.** OrgAsk, SpiceDB and Temporal each have a role that can't bypass row-level
security or open another's database. The superuser has no password, so it can only connect from inside the Postgres
container.

**7. `.env` reaches OrgAsk, except the passwords of the others.** The names of model keys and tool tokens are up to the
customer (`env:NAME`), so Compose can't list them. The passwords of SpiceDB's and Temporal's databases are blanked for
OrgAsk: it's the only program with internet access, and with them it could change permissions and workflows directly in the
database. A new password for another program must be blanked there too; the self-test checks these two.

**8. We pin every version,** except the Java base images, which should get security fixes on every build. Temporal must be
updated one minor version at a time, so before the first
release we need a rule for customers who skip versions.

## Alternatives
- **`temporalio/auto-setup`**, used in many examples: deprecated, and it sets up more than we use.
- **`temporal server start-dev --db-filename`:** worked in a test (#41), but Temporal says it's for development only.
- **One password for everything**, or passwords made inside a container: the first gives each program the others' data. The
  second hides them from whoever has to restore a backup.
- **A list of allowed names instead of all of `.env`:** safer in general, but then every new tool token means editing
  `compose.yaml`, and forgetting that looks like a wrong token.

## Consequences
- The Postgres volume holds everything, waiting questions included. `docker compose down` keeps it, `down -v` deletes it.
- Postgres sets itself up only once. If that first start is interrupted, it stays unhealthy until `docker compose down -v`,
  which costs nothing at that point.
- The passwords count at the first start. Changing one later means changing the database role too.
- `NUM_HISTORY_SHARDS` is 512 and can't be changed after the first start. That is Temporal's advice for small installations.
- CI starts all of it, asks a question, restarts everything while the question waits for a person, and answers it
  (`scripts/test-compose.sh`).
- Not solved here: backups and restoring them, moving between Temporal versions, and a published image.
