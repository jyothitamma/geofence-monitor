# Building and patching inside the air gap

Today the images are built on a connected machine and carried in as files. Where no public
registry can be reached at all, I would set up the following inside the site.

**Mirrors, filled from outside through one controlled path.** A private container registry (for
example Harbor or a plain `registry:2`) holding the three base images by digest (temurin JRE, PostGIS,
nginx), a Maven repository manager (Nexus or Artifactory) holding every Maven dependency, and an npm
mirror (Verdaccio or the same Nexus). They are filled from a connected staging machine: dependencies
are resolved there from the pinned versions (`pom.xml`, `package-lock.json`, image digests), checked
(checksums, signatures where published, a vulnerability scan) and carried in on approved media. Maven
`settings.xml`, `.npmrc` and the Dockerfiles' `FROM` lines then point at the internal hosts. Because
every version is pinned, a build inside gives the same artefacts as one outside.

**Build inside.** A build machine runs `deploy/build-images.sh` against the mirrors: Maven with
`-o` once the local repository is filled, `npm ci` (lock file only), `docker build` with
`--pull=false` from the internal base images. Images are tagged with the version and pushed to the
internal registry; `docker save` produces the bundle for sites that have no registry.

**Patching.** A security fix to a base image or a library is a new pinned version: update the digest
or version, bring the new artefact in through the same checked path, rebuild, run the full test suite
inside (Testcontainers uses the internal PostGIS image), and ship a new tagged version. Rollout follows
the same one-instance-at-a-time upgrade as CR-1, so a patch causes no downtime, and the previous
images stay in the registry for rollback. The database image is patched within its major version;
a PostgreSQL major upgrade is a planned change with its own procedure (dump/restore or `pg_upgrade`).
